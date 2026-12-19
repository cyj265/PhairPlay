package com.phairplay.airplay.handshake

import com.phairplay.airplay.VideoDecoder

/**
 * AnnexBNalScanner — locates NAL units inside an Annex-B H.264 byte stream.
 *
 * WHY: mirror video frames arrive as Annex-B (a start code in front of every NAL unit).
 * The receiver has to look inside the stream for two reasons:
 *  - the SPS/PPS may travel in band (inside a video frame) instead of the type-1
 *    configuration record;
 *  - when the sender rotates the phone it changes the picture size mid-session and the
 *    new size is announced only by a new SPS. A running MediaCodec keeps the size of the
 *    first configuration it saw, so the receiver must notice the new SPS itself.
 *
 * Pure Kotlin, no Android dependency: the frame data comes from the network, so it is
 * treated as untrusted input and every access is bounds-checked.
 */
internal object AnnexBNalScanner {
    /** NAL type of an IDR slice — the resync point of the stream. */
    const val NAL_SLICE_IDR = 5

    /** NAL type of the sequence parameter set — the picture size lives here. */
    const val NAL_SPS = 7

    /** NAL type of the picture parameter set. */
    const val NAL_PPS = 8

    /**
     * Returns the first NAL unit of [nalType] (including its one-byte NAL header, matching
     * the SPS/PPS bytes of the configuration record) or null when the stream carries none.
     *
     * Handles 3-byte (00 00 01) and 4-byte (00 00 00 01) start codes, NAL units terminated
     * by the next start code or by the end of the buffer, and ignores bytes before the first
     * start code. Trailing zero bytes belonging to the next start code are trimmed.
     */
    fun findNal(annexB: ByteArray, nalType: Int): ByteArray? {
        val n = annexB.size
        var i = 0
        while (i + 3 <= n) {
            val startLen = startCodeLengthAt(annexB, i)
            if (startLen == 0) {
                i++
                continue
            }
            val nalStart = i + startLen
            if (nalStart >= n) return null

            var j = nalStart
            while (j + 2 < n && startCodeLengthAt(annexB, j) == 0) j++
            val nalEnd = if (j + 2 < n) j else n

            var end = nalEnd
            while (end > nalStart && annexB[end - 1].toInt() == 0) end--
            if (end > nalStart && (annexB[nalStart].toInt() and 0x1F) == nalType) {
                return annexB.copyOfRange(nalStart, end)
            }
            if (nalEnd >= n) return null
            i = nalEnd
        }
        return null
    }

    private fun startCodeLengthAt(b: ByteArray, i: Int): Int {
        val n = b.size
        if (i + 2 >= n) return 0
        if (b[i].toInt() != 0 || b[i + 1].toInt() != 0) return 0
        if (b[i + 2].toInt() == 1) return 3
        if (i + 3 < n && b[i + 2].toInt() == 0 && b[i + 3].toInt() == 1) return 4
        return 0
    }
}

/**
 * MirrorRotationPolicy — decides whether an in-band SPS asks for a decoder rebuild.
 *
 * WHY: the receiver advertises the AirPlay "Screen Rotate" feature, so the sender may
 * rotate the picture mid-session. The new picture size is carried by an SPS in front of
 * the next IDR; MediaCodec never corrects the size of a running decoder, so the receiver
 * has to recognise the new SPS and rebuild the decoder itself.
 *
 * Safety: a broken SPS or a missing PPS must never take down a working decoder — only a
 * parseable SPS with a plausibly new resolution and an available PPS triggers a rebuild.
 * An SPS that repeats the current configuration (or only differs in non-size fields) is
 * ignored so the decoder is not churned.
 *
 * The decision is a pure function of the cached configuration and the frame, testable on
 * a plain JVM without a decoder or a device.
 */
internal object MirrorRotationPolicy {
    /**
     * Outcome of the decision.
     *
     * @param reconfigure true when the caller must rebuild the decoder with [sps]/[pps]
     * @param sps         the new SPS (with NAL header) when [reconfigure] is true
     * @param pps         the PPS to use with it (in-band one, else the cached one)
     * @param width       width parsed from the in-band SPS (0 when none/unparsable)
     * @param height      height parsed from the in-band SPS (0 when none/unparsable)
     * @param reason      short explanation for the diagnostic log
     */
    data class Decision(
        val reconfigure: Boolean,
        val sps: ByteArray? = null,
        val pps: ByteArray? = null,
        val width: Int = 0,
        val height: Int = 0,
        val reason: String,
    )

    private const val MIN_DIMENSION = 64
    private const val MAX_DIMENSION = 8192

    /**
     * Evaluates [frame] against the configuration the decoder currently runs with.
     *
     * @param currentSps the SPS the decoder was configured with, or null before first config
     * @param currentPps the PPS the decoder was configured with, or null
     * @param frame      one Annex-B video frame
     */
    fun evaluate(currentSps: ByteArray?, currentPps: ByteArray?, frame: ByteArray): Decision {
        val sps = AnnexBNalScanner.findNal(frame, AnnexBNalScanner.NAL_SPS)
            ?: return Decision(false, reason = "no in-band SPS")
        if (currentSps != null && sps.contentEquals(currentSps)) {
            return Decision(false, reason = "in-band SPS unchanged")
        }
        val size = parseSize(sps)
            ?: return Decision(false, reason = "in-band SPS unparsable — keeping running decoder")
        val currentSize = currentSps?.let { parseSize(it) }
        if (currentSize != null && currentSize == size) {
            return Decision(
                false, width = size.first, height = size.second,
                reason = "resolution unchanged (${size.first}x${size.second})",
            )
        }
        val pps = AnnexBNalScanner.findNal(frame, AnnexBNalScanner.NAL_PPS) ?: currentPps
            ?: return Decision(
                false, width = size.first, height = size.second,
                reason = "new SPS without PPS — keeping running decoder",
            )
        return Decision(
            reconfigure = true, sps = sps, pps = pps,
            width = size.first, height = size.second,
            reason = "picture size -> ${size.first}x${size.second}",
        )
    }

    private fun parseSize(sps: ByteArray): Pair<Int, Int>? =
        VideoDecoder.parseSpsResolution(sps)?.takeIf { (w, h) ->
            w in MIN_DIMENSION..MAX_DIMENSION && h in MIN_DIMENSION..MAX_DIMENSION
        }
}

/**
 * MirrorReconnectPolicy — decides what the reader does when the data connection ends.
 *
 * WHY: the sender may close the mirror data connection and open a new one on the same
 * port when it changes the picture size (phone rotated). The AirPlay session is still up,
 * so the receiver waits briefly for the new connection instead of ending the mirror.
 * The wait is bounded: when the session is gone or the sender does not come back within
 * [WAIT_TIMEOUT_MS] (or reconnects more than [MAX_RECONNECTS] times), the reader ends.
 *
 * Note: the AES-CTR keystream belongs to the stream (the SETUP), not to the TCP
 * connection — the cipher is NOT reset on reconnect (same as RPiPlay, where the AES
 * context is created once per mirror session).
 */
internal object MirrorReconnectPolicy {
    /** Maximum number of sender reconnects within one mirror stream session. */
    const val MAX_RECONNECTS = 4

    /** How long the reader waits for the sender to reopen the data connection. */
    const val WAIT_TIMEOUT_MS = 5000

    enum class Action { WAIT_FOR_RECONNECT, END_SESSION }

    /**
     * @param sessionRunning  true while the mirror session is still up
     * @param reconnectsSoFar reconnects already accepted in this session
     */
    fun decide(sessionRunning: Boolean, reconnectsSoFar: Int): Action =
        if (sessionRunning && reconnectsSoFar < MAX_RECONNECTS) Action.WAIT_FOR_RECONNECT
        else Action.END_SESSION
}
