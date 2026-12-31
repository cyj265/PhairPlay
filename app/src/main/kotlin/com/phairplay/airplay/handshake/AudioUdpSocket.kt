package com.phairplay.airplay.handshake

import com.phairplay.util.Logger
import java.io.IOException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * AudioUdpSocket — the UDP socket for the AirPlay mirror audio, bound in both address families
 * on one port.
 *
 * WHY: the sender delivers audio to the address family it used for the RTSP connection — an
 * iPhone uses IPv4, a Mac can use the IPv6 link-local address. The old IPv6-only wildcard socket
 * never saw IPv4 traffic on stacks that do not dual-stack it, so an iPhone mirror had picture
 * but no sound (upstream ec0b20c, #25).
 *
 * HOW: open the IPv6 wildcard first (it owns the port), then try to bind the IPv4 wildcard on the
 * SAME port (the SETUP answer names only one port). If that fails the port is taken by a
 * dual-stack IPv6 socket which already receives IPv4, so no second socket is needed. Without
 * IPv6 the socket falls back to IPv4 alone.
 */
internal class AudioUdpSocket {

    /** Sockets to read from — one per address family in use. */
    val sockets: List<DatagramSocket>

    /** The UDP port the sender has to address. */
    val port: Int

    init {
        val ipv6 = open(IPV6_WILDCARD, 0)
        if (ipv6 != null) {
            port = ipv6.localPort
            val ipv4 = open(IPV4_WILDCARD, port)
            if (ipv4 != null) {
                sockets = listOf(ipv6, ipv4)
                Logger.i("AudioUdpSocket: port $port on IPv6 and IPv4 wildcard")
            } else {
                sockets = listOf(ipv6)
                Logger.i("AudioUdpSocket: port $port on IPv6 wildcard only (dual-stack)")
            }
        } else {
            val ipv4 = open(IPV4_WILDCARD, 0)
                ?: throw IOException("No UDP socket could be opened for AirPlay audio")
            port = ipv4.localPort
            sockets = listOf(ipv4)
            Logger.i("AudioUdpSocket: port $port on IPv4 wildcard (no IPv6)")
        }
    }

    /** Closes every socket of the pair. */
    fun close() {
        sockets.forEach { s -> runCatching { s.close() } }
    }

    private fun open(wildcard: String, port: Int): DatagramSocket? = try {
        DatagramSocket(null).apply {
            reuseAddress = true
            bind(InetSocketAddress(InetAddress.getByName(wildcard), port))
        }
    } catch (e: Exception) {
        Logger.w("AudioUdpSocket $wildcard:$port open failed: ${e.message}")
        null
    }

    private companion object {
        const val IPV4_WILDCARD = "0.0.0.0"
        const val IPV6_WILDCARD = "::"
    }
}
