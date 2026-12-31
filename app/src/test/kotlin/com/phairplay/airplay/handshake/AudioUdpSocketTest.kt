package com.phairplay.airplay.handshake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetAddress

/**
 * AudioUdpSocketTest — proves the mirror audio socket receives on IPv4 and IPv6 on one port
 * (upstream ec0b20c, #25). Runs on the host JVM, no television or sender needed.
 */
class AudioUdpSocketTest {

    @Test
    fun `every socket of the pair announces the same port`() {
        val socket = AudioUdpSocket()
        try {
            assertTrue("announced port must not be 0", socket.port > 0)
            assertTrue("at least one socket must be open", socket.sockets.isNotEmpty())
            socket.sockets.forEach { s ->
                assertEquals("socket port differs from the SETUP answer", socket.port, s.localPort)
            }
        } finally {
            socket.close()
        }
    }

    @Test
    fun `a datagram over IPv4 arrives on the announced port`() {
        val socket = AudioUdpSocket()
        try {
            send("127.0.0.1", socket.port)
            assertNotNull("no datagram arrived over IPv4", receive(socket))
        } finally {
            socket.close()
        }
    }

    @Test
    fun `a datagram over IPv6 arrives on the announced port`() {
        val socket = AudioUdpSocket()
        try {
            assumeTrue(
                "host has no IPv6 socket",
                socket.sockets.any { it.localAddress is Inet6Address }
            )
            send("::1", socket.port)
            assertNotNull("no datagram arrived over IPv6", receive(socket))
        } finally {
            socket.close()
        }
    }

    @Test
    fun `a closed socket releases the port`() {
        val socket = AudioUdpSocket()
        val port = socket.port
        socket.close()

        val rebound = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                bind(java.net.InetSocketAddress(InetAddress.getByName("0.0.0.0"), port))
            }
        } catch (_: Exception) {
            null
        }
        assertNotNull("port $port was not released", rebound)
        rebound?.close()
    }

    private fun send(address: String, port: Int) {
        DatagramSocket().use { sender ->
            val payload = "audio".toByteArray()
            sender.send(DatagramPacket(payload, payload.size, InetAddress.getByName(address), port))
        }
    }

    private fun receive(socket: AudioUdpSocket): ByteArray? {
        val deadline = System.currentTimeMillis() + RECEIVE_TIMEOUT_MS
        val buffer = ByteArray(64)
        while (System.currentTimeMillis() < deadline) {
            for (s in socket.sockets) {
                s.soTimeout = 100
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    s.receive(packet)
                    return packet.data.copyOf(packet.length)
                } catch (_: java.net.SocketTimeoutException) {
                    // try the next socket / next round
                } catch (_: Exception) {
                    return null
                }
            }
        }
        return null
    }

    private companion object {
        const val RECEIVE_TIMEOUT_MS = 3_000L
    }
}
