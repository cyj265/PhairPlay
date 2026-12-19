package com.phairplay.airplay.handshake

import android.view.Surface
import com.phairplay.airplay.StreamStats
import com.phairplay.airplay.VideoDecoder
import com.phairplay.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * MirrorStreamServer — receives and decodes the AirPlay 2 mirroring video stream.
 *
 * macOS connects to [dataPort] and sends [128-byte header][payload] packets:
 *  - payload_size = little-endian int at header offset 0
 *  - payload_type = little-endian short at header offset 4, low byte
 *      • type 1: unencrypted avcC (SPS/PPS) → (re)configure the decoder
 *      • type 0: AES-CTR-encrypted H.264 (AVCC) → decrypt, convert to Annex-B, decode
 *
 * Architecture: a network thread reads + decrypts packets (keeping the AES-CTR keystream strictly
 * ordered) and pushes work onto a bounded queue; a separate decoder thread consumes it. This way
 * the socket is always drained fast — if the decoder can't keep up (this SoC is modest, and the
 * audio codec competes for resources), frames are dropped from the queue instead of stalling the
 * socket, which previously caused macOS to drop the whole session.
 *
 * Reference: RPiPlay lib/raop_rtp_mirror.c (raop_rtp_mirror_thread).
 */
class MirrorStreamServer(
    aesKey: ByteArray,
    ecdhSecret: ByteArray,
    streamConnectionId: Long,
    private val surfaceProvider: () -> Surface?,
    private val width: Int = 1920,
    private val height: Int = 1080,
    /** How long the reader waits for a sender that reopens the data connection (tests shorten it). */
    private val reconnectWaitMs: Int = MirrorReconnectPolicy.WAIT_TIMEOUT_MS,
) {
    private sealed class Item
    private class Config(val sps: ByteArray, val pps: ByteArray) : Item()
    private class Frame(val annexB: ByteArray) : Item()

    private val cipher = MirrorCrypto.streamCipher(aesKey, ecdhSecret, streamConnectionId)
    private val serverSocket = ServerSocket(0)            // OS-assigned free port
    private val queue = ArrayBlockingQueue<Item>(QUEUE_CAPACITY)

    @Volatile private var running = false
    @Volatile private var client: Socket? = null
    @Volatile private var decoder: VideoDecoder? = null   // owned by the decoder thread
    private var lastSps: ByteArray? = null
    private var lastPps: ByteArray? = null
    // The Surface the current decoder was built against. The SurfaceView destroys its Surface when
    // the app backgrounds and creates a NEW one on return, so we watch for the identity changing
    // and rebuild the decoder — otherwise video stays black after foregrounding.
    @Volatile private var configuredSurface: Surface? = null
    private var framePtsUs = 0L
    private var framesIn = 0
    private var framesDropped = 0
    private var lastStatMs = 0L
    // Sender closed and reopened the data connection on the same port (rotation / size change).
    private var reconnectCount = 0
    // In-band SPS adopted and decoder rebuilt for a new picture size.
    private var spsChangeCount = 0
    // Set by the reader thread when a frame is dropped under load; the decoder thread then skips
    // frames until the next keyframe (IDR) so it never decodes a reference-broken, corrupt stream.
    @Volatile private var awaitingKeyframe = false

    /** The OS-assigned TCP port macOS should connect to (returned in the SETUP response). */
    val dataPort: Int get() = serverSocket.localPort

    fun start(scope: CoroutineScope) {
        running = true
        StreamStats.videoReconnects = 0
        StreamStats.videoSpsChanges = 0
        scope.launch(Dispatchers.IO) { runReader() }
        scope.launch(Dispatchers.IO) { runDecoder() }
    }

    fun stop() {
        running = false
        runCatching { client?.close() }
        runCatching { serverSocket.close() }
        queue.clear()
        Logger.i("MirrorStreamServer stopped")
    }

    // ─── Network reader thread: read + decrypt (ordered), enqueue, never block on decode ──────
    private fun runReader() {
        try {
            Logger.i("MirrorStreamServer listening on data port $dataPort")
            var connectedOnce = false
            while (running) {
                if (connectedOnce) {
                    // The previous data connection ended while the session is still up. The sender
                    // may reopen it on the same port (phone rotated / picture size changed). Wait a
                    // bounded time; if it does not return, end the mirror as before.
                    if (MirrorReconnectPolicy.decide(running, reconnectCount) ==
                        MirrorReconnectPolicy.Action.END_SESSION) {
                        Logger.i("Mirror: data connection closed — reconnect limit reached " +
                            "(reconnects=$reconnectCount) — ending mirror")
                        break
                    }
                    Logger.i("Mirror: data connection closed — waiting up to ${reconnectWaitMs}ms " +
                        "for the sender to reopen it (reconnects=$reconnectCount)")
                    serverSocket.soTimeout = reconnectWaitMs
                }
                val socket = try {
                    serverSocket.accept()
                } catch (e: SocketTimeoutException) {
                    Logger.i("Mirror: sender did not reopen the data connection within " +
                        "${reconnectWaitMs}ms — ending mirror")
                    break
                } catch (e: Exception) {
                    if (running) Logger.e("Mirror accept failed", e)
                    break
                }
                if (connectedOnce) {
                    reconnectCount++
                    StreamStats.videoReconnects = reconnectCount
                    // The new connection starts a fresh encoder stream: wait for its IDR so no
                    // frame from the reopened stream is decoded against the old references.
                    // NOTE: the AES-CTR cipher is deliberately NOT reset — the keystream belongs
                    // to the SETUP stream (streamConnectionID), not to the TCP connection.
                    awaitingKeyframe = true
                    Logger.i("Mirror: sender reopened the data connection (#$reconnectCount) — " +
                        "resyncing at next keyframe")
                }
                connectedOnce = true
                client = socket
                serveConnection(socket)
                if (!running) break
            }
        } catch (e: Exception) {
            if (running) Logger.e("Mirror reader error", e)
        } finally {
            running = false
            runCatching { client?.close() }
            client = null
            runCatching { serverSocket.close() }
            Logger.i("Mirror data connection ended")
        }
    }

    /** Reads the [128-byte header][payload] packets of one accepted data connection. */
    private fun serveConnection(socket: Socket) {
        try {
            Logger.i("Mirror data connection from ${socket.inetAddress.hostAddress}")
            val input = socket.getInputStream()
            val header = ByteArray(128)
            while (running && !socket.isClosed) {
                if (!readFully(input, header, 128)) break
                val payloadSize = leInt(header, 0)
                val payloadType = leShort(header, 4) and 0xFF
                if (payloadSize <= 0 || payloadSize > MAX_PAYLOAD) {
                    Logger.w("Mirror: bad payloadSize=$payloadSize type=$payloadType — closing connection")
                    break
                }
                val payload = ByteArray(payloadSize)
                if (!readFully(input, payload, payloadSize)) break
                when (payloadType) {
                    0 -> {
                        // ALWAYS advance the AES-CTR keystream, in order, for every video payload —
                        // skipping any packet desyncs the keystream and corrupts all later frames.
                        val annexB = MirrorCrypto.avccToAnnexB(cipher.update(payload))
                        if (annexB.isNotEmpty()) enqueue(Frame(annexB))
                    }
                    1 -> parseConfig(payload)?.let { enqueue(it) }
                    else -> Logger.v("Mirror: ignoring payload type $payloadType ($payloadSize B)")
                }
            }
        } catch (e: Exception) {
            if (running) Logger.w("Mirror data connection error: ${e.message}")
        } finally {
            runCatching { socket.close() }
            if (client === socket) client = null
        }
    }

    /** Bounded enqueue — if the decoder is behind, drop the oldest item to keep latency bounded. */
    private fun enqueue(item: Item) {
        framesIn++
        if (!queue.offer(item)) {
            queue.poll()
            queue.offer(item)
            framesDropped++
            awaitingKeyframe = true        // a frame was lost — resync the decoder at the next IDR
        }
        StreamStats.videoQueue = queue.size
        if (framesIn % 300 == 0) {
            val now = System.currentTimeMillis()
            if (lastStatMs != 0L) StreamStats.videoFps = (300_000L / (now - lastStatMs).coerceAtLeast(1)).toInt()
            lastStatMs = now
            StreamStats.videoDropPct = framesDropped * 100 / framesIn
            Logger.i("Video stats: in=$framesIn dropped=$framesDropped " +
                "(${StreamStats.videoDropPct}%) queue=${queue.size}/$QUEUE_CAPACITY " +
                "${StreamStats.videoFps}fps reconnects=$reconnectCount spsChanges=$spsChangeCount")
        }
    }

    private fun parseConfig(payload: ByteArray): Config? = try {
        val spsSize = ((payload[6].toInt() and 0xFF) shl 8) or (payload[7].toInt() and 0xFF)
        val sps = payload.copyOfRange(8, 8 + spsSize)
        val ppsLenOffset = 8 + spsSize + 1                   // skip the 1-byte PPS count
        val ppsSize = ((payload[ppsLenOffset].toInt() and 0xFF) shl 8) or
            (payload[ppsLenOffset + 1].toInt() and 0xFF)
        Config(sps, payload.copyOfRange(ppsLenOffset + 2, ppsLenOffset + 2 + ppsSize))
    } catch (e: Exception) {
        Logger.e("Mirror: failed to parse SPS/PPS", e); null
    }

    // ─── Decoder thread: consume the queue; the only thread that touches the decoder ──────────
    private fun runDecoder() {
        try {
            while (running) {
                val item = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                when (item) {
                    is Config -> configureDecoder(item.sps, item.pps)
                    is Frame -> decodeFrame(item.annexB)
                }
            }
        } catch (e: Exception) {
            if (running) Logger.e("Mirror decoder thread error", e)
        } finally {
            decoder?.release()
            decoder = null
        }
    }

    private fun configureDecoder(sps: ByteArray, pps: ByteArray) {
        // New SPS/PPS (or first config) — cache it and (re)build against the current surface.
        val d = decoder
        val surface = awaitSurface()
        if (d != null && d.isHealthy && sps.contentEquals(lastSps) && pps.contentEquals(lastPps) &&
            surface === configuredSurface) return
        lastSps = sps
        lastPps = pps
        rebuildDecoder(surface)
    }

    /**
     * (Re)creates the decoder for [surface] from the cached SPS/PPS. Safe to call on a surface
     * change (app background→foreground): releases the old decoder and resyncs at the next keyframe.
     * If the surface or config isn't available yet, leaves the decoder null and retries on a later
     * frame (frames are dropped until then).
     */
    private fun rebuildDecoder(surface: Surface?) {
        decoder?.release()
        decoder = null
        configuredSurface = surface
        val sps = lastSps ?: return
        val pps = lastPps ?: return
        if (surface == null) return                            // backgrounded — wait for the surface to return
        decoder = buildDecoder(surface, sps, pps)
        awaitingKeyframe = true                                // a fresh decoder must start at an IDR
        StreamStats.videoRes = resolutionLabel(sps) ?: "${width}x${height}"
        Logger.i("Mirror decoder (re)built for surface (sps=${sps.size}B pps=${pps.size}B " +
            "res=${StreamStats.videoRes})")
    }

    /** Builds a decoder for [surface] with [sps]/[pps]; null (logged) when the codec rejects it. */
    private fun buildDecoder(surface: Surface, sps: ByteArray, pps: ByteArray): VideoDecoder? = try {
        val sc = MirrorCrypto.START_CODE
        VideoDecoder(surface).also { it.initialize(sc + sps, sc + pps, width, height) }
    } catch (e: Exception) {
        // A failed rebuild must not take down the decoder thread/session: the next keyframe's
        // SPS triggers another attempt (or the sender sends a fresh configuration record).
        Logger.e("Mirror: decoder build failed (sps=${sps.size}B pps=${pps.size}B)", e)
        null
    }

    /**
     * Handles an SPS/PPS that travels in band. When the sender rotated the phone, the new
     * picture size is announced only by the SPS in front of the next IDR; a running MediaCodec
     * keeps the old size, so the decoder is rebuilt here.
     */
    private fun applyInBandConfig(annexB: ByteArray) {
        val decision = MirrorRotationPolicy.evaluate(lastSps, lastPps, annexB)
        if (!decision.reconfigure) return
        val sps = decision.sps ?: return
        val pps = decision.pps ?: return
        val surface = surfaceProvider()
        if (surface == null) {
            Logger.w("Mirror: in-band SPS (${decision.width}x${decision.height}) but no surface — " +
                "waiting for the next keyframe")
            return
        }
        decoder?.release()
        decoder = null
        configuredSurface = surface
        val built = buildDecoder(surface, sps, pps)
        decoder = built
        awaitingKeyframe = true
        if (built == null) {
            // Keep lastSps/lastPps on the old config so the next keyframe with this SPS retries.
            Logger.w("Mirror: in-band SPS ${decision.width}x${decision.height} — decoder build " +
                "failed, will retry at the next SPS")
            return
        }
        lastSps = sps
        lastPps = pps
        spsChangeCount++
        StreamStats.videoSpsChanges = spsChangeCount
        StreamStats.videoRes = "${decision.width}x${decision.height}"
        Logger.i("Mirror: in-band SPS accepted (${decision.reason}) — decoder rebuilt " +
            "(sps=${sps.size}B pps=${pps.size}B)")
    }

    private fun resolutionLabel(sps: ByteArray): String? =
        VideoDecoder.parseSpsResolution(sps)?.let { (w, h) -> "${w}x$h" }

    private fun decodeFrame(annexB: ByteArray) {
        // Follow a mid-session rotation / size change first: the new SPS arrives in band.
        applyInBandConfig(annexB)
        // Re-attach to the live Surface if it changed (the app was backgrounded and returned, so the
        // SurfaceView made a new Surface). Without this, video stays black after foregrounding.
        val liveSurface = surfaceProvider()
        if (liveSurface !== configuredSurface) {
            Logger.i("Mirror: surface ${if (liveSurface == null) "lost" else "changed"} — re-attaching decoder")
            rebuildDecoder(liveSurface)
        }
        val d = decoder ?: return                              // need surface + SPS/PPS first
        if (!d.isHealthy) {                                    // error state — drop, await next config
            Logger.w("Mirror: decoder unhealthy — dropping, awaiting new SPS/PPS")
            d.release(); decoder = null; configuredSurface = null; lastSps = null; lastPps = null
            return
        }
        if (awaitingKeyframe) {
            // After a dropped frame or a reopened connection the stream is reference-broken; skip
            // until the next IDR so we don't feed predicted frames with missing references.
            if (!isKeyframe(annexB)) return
            awaitingKeyframe = false
            Logger.i("Mirror: resynced on keyframe")
        }
        if (framePtsUs == 0L) Logger.i("Mirror: first video frame fed to decoder (${annexB.size}B)")
        d.decodeNalUnit(annexB, framePtsUs)
        framePtsUs += FRAME_INTERVAL_US
    }

    /** True if the Annex-B frame contains an IDR NAL unit (type 5) — a decodable resync point. */
    private fun isKeyframe(annexB: ByteArray): Boolean =
        AnnexBNalScanner.findNal(annexB, AnnexBNalScanner.NAL_SLICE_IDR) != null

    /** The streaming Surface appears shortly after CONNECTED is emitted; poll briefly. */
    private fun awaitSurface(): Surface? {
        repeat(SURFACE_WAIT_TRIES) {
            if (!running) return null
            surfaceProvider()?.let { return it }
            try { Thread.sleep(SURFACE_WAIT_MS) } catch (_: InterruptedException) { return null }
        }
        return surfaceProvider()
    }

    private fun readFully(input: InputStream, buf: ByteArray, len: Int): Boolean {
        var read = 0
        while (read < len) {
            val n = input.read(buf, read, len - read)
            if (n == -1) return false
            read += n
        }
        return true
    }

    private fun leInt(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun leShort(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    companion object {
        private const val MAX_PAYLOAD = 8 * 1024 * 1024        // 8 MB sanity cap per frame
        private const val FRAME_INTERVAL_US = 1_000_000L / 60  // monotonic PTS hint (~60fps)
        private const val QUEUE_CAPACITY = 90                  // ~1.5s @60fps before dropping
        private const val SURFACE_WAIT_TRIES = 50
        private const val SURFACE_WAIT_MS = 100L
    }
}
