package com.phairplay.airplay

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.view.Surface
import com.phairplay.util.Logger

/**
 * Creates and starts the first usable H.264 decoder for AirPlay mirroring.
 *
 * The system default codec is tried first (hardware on most boxes). Some Amlogic
 * ROMs kill the codec HAL process while instantiating the hardware AVC component;
 * ExoPlayer already falls back to `OMX.google.h264.decoder` in that case, and
 * mirroring needs the same safety net, so software AVC decoders follow as
 * candidates before giving up.
 */
internal object AvcDecoderFactory {

    private const val SOFTWARE_AVC_FALLBACK = "OMX.google.h264.decoder"

    @Throws(IllegalStateException::class)
    fun create(format: MediaFormat, surface: Surface): MediaCodec {
        var lastError: Throwable? = null
        for (candidate in candidateNames()) {
            val codec = try {
                if (candidate == null) {
                    MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                } else {
                    MediaCodec.createByCodecName(candidate)
                }
            } catch (t: Throwable) {
                lastError = t
                Logger.w("H.264 decoder ${candidate ?: "default"} unavailable: ${t.message}")
                continue
            }
            try {
                // - format: what the input will look like (H.264, width, height, SPS/PPS)
                // - outputSurface: where decoded frames go (directly to screen — no copy)
                // - crypto: null (decryption already happened)
                // - flags: 0 (decoder mode)
                codec.configure(format, surface, null, 0)
                codec.start()
                Logger.i(
                    "H.264 decoder initialized: " +
                        if (candidate == null) "system default" else "$candidate (fallback)"
                )
                return codec
            } catch (t: Throwable) {
                lastError = t
                Logger.w("H.264 decoder ${candidate ?: "default"} init failed: ${t.message} — trying next")
                runCatching { codec.release() }
            }
        }
        throw IllegalStateException("No usable H.264 decoder", lastError)
    }

    /** System default first, then every software AVC decoder the platform reports. */
    private fun candidateNames(): List<String?> {
        val candidates = ArrayList<String?>()
        candidates.add(null)
        try {
            val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            for (info in infos) {
                if (info.isEncoder) continue
                if (!info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) }) continue
                if (isSoftwareAvcDecoder(info.name) && !candidates.contains(info.name)) {
                    candidates.add(info.name)
                }
            }
        } catch (t: Throwable) {
            Logger.w("Could not enumerate AVC decoders: ${t.message}")
        }
        if (!candidates.contains(SOFTWARE_AVC_FALLBACK)) candidates.add(SOFTWARE_AVC_FALLBACK)
        return candidates
    }

    /** Names that identify a Google/Android software AVC decoder on this platform. */
    internal fun isSoftwareAvcDecoder(name: String): Boolean {
        val n = name.lowercase()
        return n.contains(".google.") || n.contains("c2.android") ||
            n.contains("c2.google") || n.contains(".sw.")
    }
}
