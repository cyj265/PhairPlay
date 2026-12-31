package com.phairplay.dlna

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkRequest
import android.os.Handler
import com.phairplay.dlna.transport.AndroidStreamServer
import com.phairplay.dlna.transport.ManualSsdp
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * DlnaAdvertiserTest — the DLNA discovery lifecycle (T-15).
 *
 * WHY: the HTML server must be bound before the first SSDP announcement, and a network
 * loss must stop the advertisement and re-announce on recovery — even when the box gets
 * the same address back.
 */
class DlnaAdvertiserTest {

    private lateinit var context: Context
    private lateinit var cm: ConnectivityManager
    private lateinit var handler: Handler
    private lateinit var server: AndroidStreamServer
    private lateinit var server2: AndroidStreamServer
    private lateinit var ssdp: ManualSsdp
    private var ip: String? = "192.168.10.11"
    private var callback: ConnectivityManager.NetworkCallback? = null

    private val serverQueue = ArrayDeque<AndroidStreamServer>()
    private val ssdpQueue = ArrayDeque<ManualSsdp>()

    @Before
    fun setUp() {
        context = mockk(relaxed = true)
        cm = mockk(relaxed = true)
        handler = mockk(relaxed = true)
        every { context.applicationContext } returns context
        every { context.getSystemService(Context.CONNECTIVITY_SERVICE) } returns cm
        every { handler.post(any()) } answers {
            firstArg<Runnable>().run()
            true
        }
        val cb = slot<ConnectivityManager.NetworkCallback>()
        every { cm.registerNetworkCallback(any<NetworkRequest>(), capture(cb)) } answers {
            callback = cb.captured
        }

        server = mockk(relaxed = true)
        server2 = mockk(relaxed = true)
        every { server.port } returns 8899
        every { server.isServing } returns true
        every { server2.port } returns 8899
        every { server2.isServing } returns true
        ssdp = mockk(relaxed = true)
    }

    private fun advertiser(): DlnaAdvertiser = DlnaAdvertiser(
        context = context,
        mainHandler = handler,
        newServer = { serverQueue.removeFirst() },
        newSsdp = { ssdpQueue.removeFirst() },
        currentIp = { ip },
        networkRequest = { mockk<NetworkRequest>(relaxed = true) },
    )

    @Test
    fun `start binds the description server before announcing`() {
        val order = mutableListOf<String>()
        every { server.start(any()) } answers { order.add("server.start") }
        every { ssdp.start(any(), any()) } answers { order.add("ssdp.start") }
        serverQueue.add(server)
        ssdpQueue.add(ssdp)

        val advertiser = advertiser()
        val port = advertiser.start()

        assertEquals(8899, port)
        assertEquals(listOf("server.start", "ssdp.start"), order)
        verify(exactly = 1) { ssdp.start("192.168.10.11", 8899) }
        assertTrue(advertiser.isServing)
    }

    @Test
    fun `network loss stops advertising and recovery re-announces on the same address`() {
        serverQueue.add(server)
        ssdpQueue.add(ssdp)
        ssdpQueue.add(ssdp)
        val advertiser = advertiser()
        advertiser.start()
        verify(exactly = 1) { ssdp.start("192.168.10.11", 8899) }

        callback!!.onLost(mockk<Network>(relaxed = true))
        verify(exactly = 1) { ssdp.stop() }

        // The box comes back with the very same address.
        callback!!.onAvailable(mockk<Network>(relaxed = true))
        verify(exactly = 2) { ssdp.start("192.168.10.11", 8899) }
        // The description server was still serving, so it was not rebuilt.
        verify(exactly = 1) { server.start(any()) }
        verify(exactly = 0) { server.stop() }
    }

    @Test
    fun `address change re-announces with the new address`() {
        serverQueue.add(server)
        ssdpQueue.add(ssdp)
        ssdpQueue.add(ssdp)
        val advertiser = advertiser()
        advertiser.start()

        ip = "192.168.10.22"
        callback!!.onLinkPropertiesChanged(
            mockk<Network>(relaxed = true),
            mockk<LinkProperties>(relaxed = true)
        )

        verify(exactly = 1) { ssdp.start("192.168.10.22", 8899) }
    }

    @Test
    fun `unchanged address does not re-announce`() {
        serverQueue.add(server)
        ssdpQueue.add(ssdp)
        val advertiser = advertiser()
        advertiser.start()

        callback!!.onLinkPropertiesChanged(
            mockk<Network>(relaxed = true),
            mockk<LinkProperties>(relaxed = true)
        )

        verify(exactly = 1) { ssdp.start(any(), any()) }
    }

    @Test
    fun `start without an address waits and advertises when the address arrives`() {
        ip = null
        serverQueue.add(server)
        ssdpQueue.add(ssdp)
        val advertiser = advertiser()
        advertiser.start()
        verify(exactly = 0) { ssdp.start(any(), any()) }

        ip = "192.168.10.33"
        callback!!.onAvailable(mockk<Network>(relaxed = true))
        verify(exactly = 1) { ssdp.start("192.168.10.33", 8899) }
    }

    @Test
    fun `a description server that is not serving is rebuilt before announcing`() {
        every { server.isServing } returns false
        serverQueue.add(server)
        serverQueue.add(server2)
        ssdpQueue.add(ssdp)
        val advertiser = advertiser()

        advertiser.start()

        verify(exactly = 1) { server.stop() }
        verify(exactly = 1) { server2.start(any()) }
        verify(exactly = 1) { ssdp.start("192.168.10.11", 8899) }
    }

    @Test
    fun `stop unregisters the callback and stops server and ssdp`() {
        serverQueue.add(server)
        ssdpQueue.add(ssdp)
        val advertiser = advertiser()
        advertiser.start()

        advertiser.stop()

        verify(exactly = 1) { cm.unregisterNetworkCallback(any<ConnectivityManager.NetworkCallback>()) }
        verify(exactly = 1) { ssdp.stop() }
        verify(exactly = 1) { server.stop() }
    }
}
