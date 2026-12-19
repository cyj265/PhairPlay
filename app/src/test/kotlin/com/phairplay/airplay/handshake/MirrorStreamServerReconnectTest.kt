package com.phairplay.airplay.handshake

import com.phairplay.airplay.StreamStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Socket

/**
 * MirrorStreamServerReconnectTest — loopback socket test of the P0 reconnect behaviour.
 *
 * WHY: a sender that rotates the phone closes the mirror data connection and opens a new
 * one on the same port. The server must accept that connection within its bounded wait,
 * count it, and end the session (releasing its port) when the sender does not come back.
 *
 * The server runs with a null surface, so frames are read/decrypted by the reader thread
 * while the decoder thread is a no-op — no MediaCodec is involved in these tests.
 */
class MirrorStreamServerReconnectTest {

    private val aesKey = ByteArray(16) { it.toByte() }
    private val ecdhSecret = ByteArray(16) { (it + 7).toByte() }
    private val streamConnectionId = 42L

    private var scope: CoroutineScope? = null
    private var server: MirrorStreamServer? = null

    @Before
    fun setUp() {
        StreamStats.resetStreams()
    }

    @After
    fun tearDown() {
        server?.stop()
        server = null
        scope?.cancel()
        scope = null
    }

    @Test
    fun `sender reopening the data connection is accepted and counted`() {
        val srv = startServer(reconnectWaitMs = 1000)
        val port = srv.dataPort

        Socket("127.0.0.1", port).use { s ->
            s.getOutputStream().write(videoPacket())
            s.getOutputStream().flush()
            Thread.sleep(100)
        }
        // The sender reopens the data connection on the same port (rotation): must be accepted.
        Socket("127.0.0.1", port).use { s ->
            s.getOutputStream().write(videoPacket())
            s.getOutputStream().flush()
            assertTrue(
                "reopened data connection was not accepted",
                awaitUntil(3000) { StreamStats.videoReconnects == 1 },
            )
            Thread.sleep(100)
        }
        assertEquals(1, StreamStats.videoReconnects)
    }

    @Test
    fun `session ends and releases its port when the sender does not come back`() {
        val srv = startServer(reconnectWaitMs = 50)
        val port = srv.dataPort

        Socket("127.0.0.1", port).use { s ->
            s.getOutputStream().write(videoPacket())
            s.getOutputStream().flush()
            Thread.sleep(100)
        }
        // Wait past the reconnect timeout; the reader must give up and close the listening port.
        Thread.sleep(1000)
        assertFalse(
            "mirror should have ended after the reconnect timeout (port $port still open)",
            canConnect(port),
        )
        assertEquals(0, StreamStats.videoReconnects)
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    private fun startServer(reconnectWaitMs: Int): MirrorStreamServer {
        val srv = MirrorStreamServer(
            aesKey = aesKey,
            ecdhSecret = ecdhSecret,
            streamConnectionId = streamConnectionId,
            surfaceProvider = { null },
            width = 1920,
            height = 1080,
            reconnectWaitMs = reconnectWaitMs,
        )
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = sc
        server = srv
        srv.start(sc)
        return srv
    }

    /** One mirror video packet: [128-byte header][AVCC payload], payload type 0. */
    private fun videoPacket(): ByteArray {
        val payload = byteArrayOf(0, 0, 0, 4, 0x65, 0x11, 0x22, 0x33)
        val header = ByteArray(128)
        header[0] = payload.size.toByte()   // LE payload size = 8
        header[4] = 0                        // payload type 0
        header[5] = 0
        return header + payload
    }

    private fun canConnect(port: Int): Boolean = try {
        Socket().use {
            it.connect(InetSocketAddress("127.0.0.1", port), 150)
            true
        }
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
}
