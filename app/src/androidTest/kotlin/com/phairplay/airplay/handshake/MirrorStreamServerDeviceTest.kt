package com.phairplay.airplay.handshake

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phairplay.airplay.StreamStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * MirrorStreamServerDeviceTest — on-device (instrumented) check of the P0 mirror-session
 * behaviour: a sender that rotates the phone closes the mirror data connection and reopens it
 * on the same port while continuing the SAME AES-CTR keystream, announcing the new picture
 * size only through the SPS in front of the next IDR.
 *
 * WHY on device: the reconnect loop and in-band SPS policy are covered by plain JVM unit tests
 * with no decoder. This test drives the real reader thread, the real MediaCodec hardware
 * decoder and a real output surface on the TV box itself:
 *
 *  1. landscape H.264 (640x360) is configured via a type-1 record and decoded — the surface
 *     receives frame callbacks and the stream reports 640x360;
 *  2. the sender closes the TCP connection, reconnects on the same port and keeps encrypting
 *     with the same keystream (no cipher reset) — the server must accept the new connection
 *     (videoReconnects) and resync at the next IDR;
 *  3. the portrait stream (360x640) carries its SPS/PPS in band on its first IDR — the
 *     decoder must be rebuilt (videoSpsChanges, videoRes=360x640) and portrait frames must
 *     reach the surface;
 *  4. when the sender stays away past the reconnect wait, the session ends and frees the port.
 *
 * The output surface is a SurfaceTexture backed by an EGL context on the listener thread
 * (ImageReader surfaces are rejected by this Amlogic decoder: it asks its window for more
 * buffers than the reader's queue allows and MediaCodec.start() throws).
 *
 * The synthetic sender reuses [MirrorCrypto.streamCipher]: AES-CTR XOR is symmetric, so the
 * cipher that decrypts the real stream also produces its ciphertext.
 */
@RunWith(AndroidJUnit4::class)
class MirrorStreamServerDeviceTest {

    private val aesKey = ByteArray(16) { (it * 11 + 3).toByte() }
    private val ecdhSecret = ByteArray(16) { (it * 7 + 9).toByte() }
    private val streamId = 0x0123456789ABCDEFL

    private lateinit var surfaceThread: HandlerThread
    private lateinit var surfaceHandler: Handler
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var surfaceTexture: SurfaceTexture? = null
    private var outputSurface: Surface? = null

    private var scope: CoroutineScope? = null
    private var server: MirrorStreamServer? = null

    private val framesAvailable = AtomicInteger(0)

    @Before
    fun setUp() {
        StreamStats.resetStreams()
        framesAvailable.set(0)
        surfaceThread = HandlerThread("mirror-surface").also { it.start() }
        surfaceHandler = Handler(surfaceThread.looper)
        val ready = CountDownLatch(1)
        surfaceHandler.post {
            try {
                eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
                val version = IntArray(2)
                check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize failed" }
                val configAttrs = intArrayOf(
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_NONE,
                )
                val configs = arrayOfNulls<EGLConfig>(1)
                val numConfigs = IntArray(1)
                check(EGL14.eglChooseConfig(eglDisplay, configAttrs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) {
                    "eglChooseConfig found no ES2 pbuffer config"
                }
                eglContext = EGL14.eglCreateContext(
                    eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT,
                    intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
                )
                eglSurface = EGL14.eglCreatePbufferSurface(
                    eglDisplay, configs[0],
                    intArrayOf(EGL14.EGL_WIDTH, 16, EGL14.EGL_HEIGHT, 16, EGL14.EGL_NONE), 0,
                )
                check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) { "eglMakeCurrent failed" }
                val tex = IntArray(1)
                GLES20.glGenTextures(1, tex, 0)
                val st = SurfaceTexture(tex[0])
                st.setOnFrameAvailableListener({ onFrameAvailable() }, surfaceHandler)
                surfaceTexture = st
                outputSurface = Surface(st)
            } finally {
                ready.countDown()
            }
        }
        assertTrue("EGL/SurfaceTexture setup did not finish", ready.await(8, TimeUnit.SECONDS))
        check(outputSurface != null) { "output surface was not created" }
    }

    @After
    fun tearDown() {
        server?.stop()
        server = null
        scope?.cancel()
        scope = null
        val done = CountDownLatch(1)
        surfaceHandler.post {
            try {
                outputSurface?.release()
                surfaceTexture?.release()
            } finally {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(eglDisplay, eglSurface)
                EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
                done.countDown()
            }
        }
        done.await(3, TimeUnit.SECONDS)
        surfaceThread.quitSafely()
    }

    @Test
    fun rotationReconnectDecodesPortraitOnDevice() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val landNals = parseNals(assets.open("land.h264").use { it.readBytes() })
        val portNals = parseNals(assets.open("port.h264").use { it.readBytes() })

        val sps = landNals.first { it[0].toInt() and 0x1F == NAL_SPS }
        val pps = landNals.first { it[0].toInt() and 0x1F == NAL_PPS }
        val landFrames = accessUnits(landNals)
        val portFrames = accessUnits(portNals)
        assertEquals("landscape fixture should have 36 frames", 36, landFrames.size)
        assertEquals("portrait fixture should have 36 frames", 36, portFrames.size)

        val srv = MirrorStreamServer(
            aesKey = aesKey,
            ecdhSecret = ecdhSecret,
            streamConnectionId = streamId,
            surfaceProvider = { outputSurface },
            width = 640,
            height = 360,
            reconnectWaitMs = RECONNECT_WAIT_MS,
        )
        server = srv
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { srv.start(it) }
        val port = srv.dataPort
        val cipher = MirrorCrypto.streamCipher(aesKey, ecdhSecret, streamId)

        // ── Phase 1: configured landscape stream ─────────────────────────────────────────
        Socket("127.0.0.1", port).use { s ->
            s.sendPacket(TYPE_CONFIG, configRecord(sps, pps))
            for (frame in landFrames) {
                s.sendPacket(TYPE_VIDEO, cipher.update(toAvcc(frame)))
                Thread.sleep(FRAME_PACE_MS)
            }
            assertTrue(
                "landscape stream did not render frames (callbacks=${framesAvailable.get()})",
                awaitUntil(8000) { framesAvailable.get() >= 8 },
            )
            assertEquals("640x360", StreamStats.videoRes)
        }
        val renderedBeforeRotation = framesAvailable.get()

        // ── Phase 2: sender reopens the data connection, same keystream, portrait in band ──
        Thread.sleep(150)
        Socket("127.0.0.1", port).use { s ->
            for (frame in portFrames) {
                s.sendPacket(TYPE_VIDEO, cipher.update(toAvcc(frame)))
                Thread.sleep(FRAME_PACE_MS)
            }
            assertTrue("reopened data connection was not accepted", awaitUntil(6000) { StreamStats.videoReconnects == 1 })
            assertTrue("in-band portrait SPS was not adopted", awaitUntil(6000) { StreamStats.videoSpsChanges == 1 })
            assertEquals("360x640", StreamStats.videoRes)
            assertTrue(
                "portrait stream did not render frames after the rotation " +
                    "(before=$renderedBeforeRotation now=${framesAvailable.get()})",
                awaitUntil(8000) { framesAvailable.get() >= renderedBeforeRotation + 8 },
            )
        }

        // ── Phase 3: sender gone → bounded wait ends the session and frees the port ───────
        // Wait out the reconnect window without probing the port: every TCP connect is itself
        // a reconnect attempt and would consume the bounded retry budget under test.
        Thread.sleep(RECONNECT_WAIT_MS + 800L)
        assertTrue(
            "mirror did not end within the reconnect wait (port $port still accepting)",
            !canConnect(port),
        )
        assertEquals("no reconnect should be counted after the sender left", 1, StreamStats.videoReconnects)
    }

    // ─── Output surface ──────────────────────────────────────────────────────────────────

    /** Runs on the EGL thread: releasing each buffer is what keeps the decoder's window open. */
    private fun onFrameAvailable() {
        try {
            surfaceTexture?.updateTexImage()
        } catch (e: Exception) {
            // A size change can make one update fail; the next frame retries.
        }
        framesAvailable.incrementAndGet()
    }

    // ─── Synthetic sender ───────────────────────────────────────────────────────────────

    /** Splits an Annex-B stream into NAL units (start code stripped, trailing zeros trimmed). */
    private fun parseNals(data: ByteArray): List<ByteArray> {
        val starts = ArrayList<IntArray>()   // [codeOffset, nalOffset]
        var i = 0
        while (i + 3 <= data.size) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                if (data[i + 2].toInt() == 1) {
                    starts.add(intArrayOf(i, i + 3)); i += 3; continue
                }
                if (i + 4 <= data.size && data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1) {
                    starts.add(intArrayOf(i, i + 4)); i += 4; continue
                }
            }
            i++
        }
        val out = ArrayList<ByteArray>(starts.size)
        for (k in starts.indices) {
            val from = starts[k][1]
            var to = if (k + 1 < starts.size) starts[k + 1][0] else data.size
            while (to > from && data[to - 1].toInt() == 0) to--
            if (to > from) out.add(data.copyOfRange(from, to))
        }
        return out
    }

    /** Groups non-VCL NALs (SPS/PPS/SEI/AUD) with the following picture slice into access units. */
    private fun accessUnits(nals: List<ByteArray>): List<List<ByteArray>> {
        val units = ArrayList<List<ByteArray>>()
        val pending = ArrayList<ByteArray>()
        for (nal in nals) {
            val type = nal[0].toInt() and 0x1F
            pending.add(nal)
            if (type in 1..5) {           // coded slice (non-IDR or IDR) = one picture
                units.add(ArrayList(pending))
                pending.clear()
            }
        }
        return units
    }

    /** AVCC payload: every NAL prefixed with its 4-byte big-endian length. */
    private fun toAvcc(unit: List<ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        for (nal in unit) {
            val n = nal.size
            out.write((n ushr 24) and 0xFF); out.write((n ushr 16) and 0xFF)
            out.write((n ushr 8) and 0xFF); out.write(n and 0xFF)
            out.write(nal)
        }
        return out.toByteArray()
    }

    /** Type-1 configuration record in the layout MirrorStreamServer.parseConfig expects. */
    private fun configRecord(sps: ByteArray, pps: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        // AVCDecoderConfigurationRecord: version, profile, compat, level, lengthSize|0xFF, numSps|0xE0
        out.write(byteArrayOf(1, 0x42, 0, 0x1F, 0xFF.toByte(), 0xE1.toByte()))
        out.write((sps.size ushr 8) and 0xFF); out.write(sps.size and 0xFF)
        out.write(sps)
        out.write(1)                                     // one PPS
        out.write((pps.size ushr 8) and 0xFF); out.write(pps.size and 0xFF)
        out.write(pps)
        return out.toByteArray()
    }

    /** [128-byte header][payload]: LE payload size at 0, payload type at 4. */
    private fun Socket.sendPacket(type: Int, payload: ByteArray) {
        val header = ByteArray(128)
        val n = payload.size
        header[0] = (n and 0xFF).toByte()
        header[1] = ((n ushr 8) and 0xFF).toByte()
        header[2] = ((n ushr 16) and 0xFF).toByte()
        header[3] = ((n ushr 24) and 0xFF).toByte()
        header[4] = type.toByte()
        getOutputStream().apply { write(header); write(payload); flush() }
    }

    // ─── Helpers ────────────────────────────────────────────────────────────────────────

    private fun canConnect(port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 150); true }
    } catch (e: Exception) {
        false
    }

    private fun awaitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(25)
        }
        return condition()
    }

    companion object {
        private const val NAL_SPS = 7
        private const val NAL_PPS = 8
        private const val TYPE_VIDEO = 0
        private const val TYPE_CONFIG = 1
        private const val FRAME_PACE_MS = 12L
        private const val RECONNECT_WAIT_MS = 3000
    }
}
