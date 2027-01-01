package com.phairplay.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [AudioFocusCoordinator]: session bookkeeping, preemption dispatch and
 * the system audio-focus seam. The Android side is replaced by [FakeSystemFocus].
 */
class AudioFocusCoordinatorTest {

    private class FakeSystemFocus : SystemAudioFocus {
        var requests = 0
        var abandons = 0
        var lastOnLoss: (() -> Unit)? = null

        override fun request(onLoss: () -> Unit): Boolean {
            requests++
            lastOnLoss = onLoss
            return true
        }

        override fun abandon() {
            abandons++
        }
    }

    private fun coordinator(
        focus: FakeSystemFocus = FakeSystemFocus(),
        preempted: MutableList<Protocol> = mutableListOf(),
    ) = Triple(
        AudioFocusCoordinator(focus) { old -> preempted.add(old.protocol) },
        focus,
        preempted
    )

    @Test
    fun `first session takes focus and requests system focus`() {
        val (c, focus, preempted) = coordinator()

        c.onProtocolState(Protocol.DLNA, ProtocolState.CONNECTED)

        assertEquals(Protocol.DLNA, c.currentHolder?.protocol)
        assertEquals(1, focus.requests)
        assertEquals(0, focus.abandons)
        assertTrue(preempted.isEmpty())
    }

    @Test
    fun `a second protocol preempts the first and requests focus`() {
        val (c, focus, preempted) = coordinator()
        c.onProtocolState(Protocol.DLNA, ProtocolState.CONNECTED)

        c.onProtocolState(Protocol.AIRPLAY, ProtocolState.CONNECTED)

        assertEquals(Protocol.AIRPLAY, c.currentHolder?.protocol)
        assertEquals(listOf(Protocol.DLNA), preempted)
        assertEquals(2, focus.requests)
        assertEquals(0, focus.abandons)
    }

    @Test
    fun `the preempted protocol reporting its end does not release the new owner`() {
        val (c, focus, preempted) = coordinator()
        c.onProtocolState(Protocol.AIRPLAY, ProtocolState.CONNECTED)
        c.onProtocolState(Protocol.DLNA, ProtocolState.CONNECTED)
        preempted.clear()

        // AirPlay's teardown finishes a moment later and reports ADVERTISING.
        c.onProtocolState(Protocol.AIRPLAY, ProtocolState.ADVERTISING)

        assertEquals(Protocol.DLNA, c.currentHolder?.protocol)
        assertEquals(0, focus.abandons)
        assertTrue(preempted.isEmpty())
    }

    @Test
    fun `ending the owning session releases focus and abandons system focus`() {
        val (c, focus, _) = coordinator()
        c.onProtocolState(Protocol.CAST, ProtocolState.CONNECTED)

        c.onProtocolState(Protocol.CAST, ProtocolState.ADVERTISING)

        assertNull(c.currentHolder)
        assertEquals(1, focus.requests)
        assertEquals(1, focus.abandons)
    }

    @Test
    fun `DISABLED and ERROR also end the session`() {
        for (terminal in listOf(ProtocolState.DISABLED, ProtocolState.ERROR)) {
            val (c, focus, _) = coordinator()
            c.onProtocolState(Protocol.AIRPLAY, ProtocolState.CONNECTED)
            c.onProtocolState(Protocol.AIRPLAY, terminal)
            assertNull("$terminal should release focus", c.currentHolder)
            assertEquals(1, focus.abandons)
        }
    }

    @Test
    fun `end without a start is ignored`() {
        val (c, focus, _) = coordinator()
        c.onProtocolState(Protocol.DLNA, ProtocolState.ADVERTISING)
        assertNull(c.currentHolder)
        assertEquals(0, focus.requests)
        assertEquals(0, focus.abandons)
    }

    @Test
    fun `repeated CONNECTED for the current holder is ignored`() {
        val (c, focus, preempted) = coordinator()
        c.onProtocolState(Protocol.AIRPLAY, ProtocolState.CONNECTED)
        val first = c.currentHolder?.sessionId
        c.onProtocolState(Protocol.AIRPLAY, ProtocolState.CONNECTED)
        val second = c.currentHolder?.sessionId

        assertEquals("repeat must not start a new session", first, second)
        assertEquals("repeat must not re-request system focus", 1, focus.requests)
        assertTrue("same protocol must not preempt itself", preempted.isEmpty())
        assertEquals(0, focus.abandons)

        c.onProtocolState(Protocol.AIRPLAY, ProtocolState.ADVERTISING)
        assertNull(c.currentHolder)
        assertEquals(1, focus.abandons)
    }

    @Test
    fun `a protocol can take focus again after its own session ended`() {
        val (c, focus, preempted) = coordinator()
        c.onProtocolState(Protocol.DLNA, ProtocolState.CONNECTED)
        val first = c.currentHolder?.sessionId
        c.onProtocolState(Protocol.DLNA, ProtocolState.ADVERTISING)
        c.onProtocolState(Protocol.DLNA, ProtocolState.CONNECTED)
        val second = c.currentHolder?.sessionId

        assertTrue("reconnect must be a new session", first != null && second != null && first != second)
        assertEquals(2, focus.requests)
        assertEquals(1, focus.abandons)
        assertTrue(preempted.isEmpty())
    }

    @Test
    fun `system focus loss stops the current holder and clears the session`() {
        val (c, focus, preempted) = coordinator()
        c.onProtocolState(Protocol.DLNA, ProtocolState.CONNECTED)

        focus.lastOnLoss?.invoke()

        assertNull(c.currentHolder)
        assertEquals(listOf(Protocol.DLNA), preempted)
        // The receiver's later ADVERTISING is stale and must not double-abandon.
        c.onProtocolState(Protocol.DLNA, ProtocolState.ADVERTISING)
        assertEquals(0, focus.abandons)
    }

    @Test
    fun `releaseAll clears everything and abandons system focus`() {
        val (c, focus, _) = coordinator()
        c.onProtocolState(Protocol.CAST, ProtocolState.CONNECTED)

        c.releaseAll()

        assertNull(c.currentHolder)
        assertEquals(1, focus.abandons)
    }

    @Test
    fun `miracast states are ignored`() {
        val (c, focus, preempted) = coordinator()
        c.onProtocolState(Protocol.MIRACAST, ProtocolState.CONNECTED)
        assertNull(c.currentHolder)
        assertEquals(0, focus.requests)
        assertTrue(preempted.isEmpty())
    }

    @Test
    fun `null system focus still arbitrates between protocols`() {
        val preempted = mutableListOf<Protocol>()
        val c = AudioFocusCoordinator(null) { old -> preempted.add(old.protocol) }
        c.onProtocolState(Protocol.CAST, ProtocolState.CONNECTED)
        c.onProtocolState(Protocol.DLNA, ProtocolState.CONNECTED)
        assertEquals(Protocol.DLNA, c.currentHolder?.protocol)
        assertEquals(listOf(Protocol.CAST), preempted)
        c.onProtocolState(Protocol.DLNA, ProtocolState.ADVERTISING)
        assertNull(c.currentHolder)
    }
}
