package com.phairplay.airplay

import com.phairplay.util.Logger

/**
 * MirrorSetupStreams — builds the `streams` answer of an AirPlay 2 mirror SETUP.
 *
 * WHY: a stream that cannot be started must not fail the whole SETUP. When a sender adds the
 * audio stream to a running mirror and the audio server cannot start, a 400 answer made the
 * sender tear the session down — the picture stopped too (upstream ec0b20c, #25). Here a failing
 * stream is left out of the answer and the mirror keeps running; only an answer with no working
 * stream at all becomes 400. A stream ignored on purpose (audio disabled in settings) is not a
 * failure.
 */
internal class MirrorSetupStreams(
    private val audioEnabled: Boolean,
    private val activeStreamTypes: MutableSet<Int>,
    private val startVideo: (streamConnectionId: Long) -> Int,
    private val startAudio: (sampleRate: Int, channels: Int, codecType: Int, framesPerPacket: Int) -> Pair<Int, Int>,
    private val startBufferedAudio: () -> Int
) {
    /** True when a requested stream could not be started (an ignored stream does not count). */
    var anyFailed: Boolean = false
        private set

    /** Maps the sender's `streams` list to the answer; failed streams are omitted. */
    fun answer(streams: List<*>): List<Map<String, Any?>> = streams.mapNotNull { s ->
        val stream = s as? Map<*, *> ?: return@mapNotNull null
        when ((stream["type"] as? Long)?.toInt()) {
            110 -> video(stream)
            96 -> audio(stream)
            103 -> bufferedAudio(stream)
            else -> {
                Logger.i("mirror SETUP stream dict: ${describe(stream)}")
                null
            }
        }
    }

    /** True when the sender asked for streams and none of them could be started. */
    fun reject(answerCount: Int): Boolean = anyFailed && answerCount == 0

    private fun video(stream: Map<*, *>): Map<String, Any?>? {
        val scid = (stream["streamConnectionID"] as? Long) ?: 0L
        val dataPort = runCatching { startVideo(scid) }.getOrElse { e ->
            Logger.e("mirror video stream could not be started", e)
            0
        }
        if (dataPort <= 0) {
            Logger.w("mirror stream type=110 not available — left out of the answer")
            anyFailed = true
            return null
        }
        activeStreamTypes.add(110)
        Logger.i("mirror stream type=110 streamConnectionID=$scid dataPort=$dataPort")
        return mapOf("type" to 110L, "dataPort" to dataPort.toLong())
    }

    private fun audio(stream: Map<*, *>): Map<String, Any?>? {
        Logger.d("mirror stream type=96 dict: ${describe(stream)}")
        if (!audioEnabled) {
            Logger.i("mirror stream type=96 ignored (audio disabled in settings)")
            return null
        }
        val sr = (stream["sr"] as? Long)?.toInt() ?: 44100
        val ch = (stream["channels"] as? Long)?.toInt() ?: 2
        val ct = (stream["ct"] as? Long)?.toInt() ?: 8   // 8 = AAC-ELD (mirror), 4 = AAC-LC, 2 = ALAC
        val spf = (stream["spf"] as? Long)?.toInt() ?: 352   // ALAC frameLength (samples/frame)
        val ports = runCatching { startAudio(sr, ch, ct, spf) }.getOrElse { e ->
            Logger.e("mirror audio stream could not be started — mirror keeps running without audio", e)
            0 to 0
        }
        val (dataPort, controlPort) = ports
        if (dataPort <= 0 || controlPort <= 0) {
            Logger.w("mirror audio stream type=96 not available — video mirror continues without audio")
            anyFailed = true
            return null
        }
        activeStreamTypes.add(96)
        Logger.i("audio stream type=96 (ct=$ct ${sr}Hz x$ch spf=$spf) dataPort=$dataPort controlPort=$controlPort")
        return mapOf("type" to 96L, "dataPort" to dataPort.toLong(), "controlPort" to controlPort.toLong())
    }

    private fun bufferedAudio(stream: Map<*, *>): Map<String, Any?>? {
        // Buffered (audio-only) AirPlay 2 — accepted + instrumented, but the macOS Music stream
        // stays FairPlay-encrypted (undecryptable), so playback is not wired.
        Logger.d("buffered audio stream type=103 dict: ${describe(stream)}")
        if (!audioEnabled) {
            Logger.i("buffered audio (type=103) ignored (audio disabled in settings)")
            return null
        }
        val dataPort = runCatching { startBufferedAudio() }.getOrElse { e ->
            Logger.e("buffered audio stream could not be started", e)
            0
        }
        if (dataPort <= 0) {
            Logger.w("buffered audio stream type=103 not available — left out of the answer")
            anyFailed = true
            return null
        }
        activeStreamTypes.add(103)
        Logger.i("buffered audio stream type=103 dataPort=$dataPort")
        return mapOf("type" to 103L, "dataPort" to dataPort.toLong())
    }

    private fun describe(stream: Map<*, *>): String =
        stream.entries.joinToString { (k, v) ->
            "$k=" + when (v) {
                is ByteArray -> "${v.size}B"
                is List<*> -> "list[${v.size}]"
                else -> v.toString()
            }
        }
}
