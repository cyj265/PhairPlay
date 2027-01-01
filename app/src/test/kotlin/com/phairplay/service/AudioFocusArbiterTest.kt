package com.phairplay.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [AudioFocusArbiter], the pure state machine behind T-12.
 */
class AudioFocusArbiterTest {

    @Test
    fun `first request is granted without preemption`() {
        val arbiter = AudioFocusArbiter()
        val grant = arbiter.request(Protocol.DLNA, "DLNA-1")
        assertEquals(FocusHolder(Protocol.DLNA, "DLNA-1"), grant.holder)
        assertNull(grant.preempted)
        assertEquals(FocusHolder(Protocol.DLNA, "DLNA-1"), arbiter.current)
    }

    @Test
    fun `a later protocol takes focus and reports the earlier holder as preempted`() {
        val arbiter = AudioFocusArbiter()
        arbiter.request(Protocol.DLNA, "DLNA-1")

        val grant = arbiter.request(Protocol.AIRPLAY, "AIRPLAY-2")

        assertEquals(FocusHolder(Protocol.AIRPLAY, "AIRPLAY-2"), grant.holder)
        assertEquals(FocusHolder(Protocol.DLNA, "DLNA-1"), grant.preempted)
        assertEquals(FocusHolder(Protocol.AIRPLAY, "AIRPLAY-2"), arbiter.current)
    }

    @Test
    fun `three protocols in a row each preempt the previous one`() {
        val arbiter = AudioFocusArbiter()
        arbiter.request(Protocol.AIRPLAY, "AIRPLAY-1")
        assertEquals(
            FocusHolder(Protocol.AIRPLAY, "AIRPLAY-1"),
            arbiter.request(Protocol.CAST, "CAST-2").preempted
        )
        assertEquals(
            FocusHolder(Protocol.CAST, "CAST-2"),
            arbiter.request(Protocol.DLNA, "DLNA-3").preempted
        )
        assertEquals(FocusHolder(Protocol.DLNA, "DLNA-3"), arbiter.current)
    }

    @Test
    fun `a newer session of the same protocol replaces the holder without preemption`() {
        val arbiter = AudioFocusArbiter()
        arbiter.request(Protocol.AIRPLAY, "AIRPLAY-1")

        val grant = arbiter.request(Protocol.AIRPLAY, "AIRPLAY-2")

        assertNull("same-protocol replacement must not ask the receiver to stop", grant.preempted)
        assertEquals(FocusHolder(Protocol.AIRPLAY, "AIRPLAY-2"), arbiter.current)
    }

    @Test
    fun `requesting the same session id again is idempotent`() {
        val arbiter = AudioFocusArbiter()
        arbiter.request(Protocol.DLNA, "DLNA-1")
        val grant = arbiter.request(Protocol.DLNA, "DLNA-1")
        assertNull(grant.preempted)
        assertEquals(FocusHolder(Protocol.DLNA, "DLNA-1"), arbiter.current)
    }

    @Test
    fun `abandon releases the current holder and returns true`() {
        val arbiter = AudioFocusArbiter()
        arbiter.request(Protocol.DLNA, "DLNA-1")

        assertTrue(arbiter.abandon(Protocol.DLNA, "DLNA-1"))
        assertNull(arbiter.current)
    }

    @Test
    fun `abandon ignores a stale session of the owning protocol`() {
        val arbiter = AudioFocusArbiter()
        arbiter.request(Protocol.AIRPLAY, "AIRPLAY-2")

        assertFalse(arbiter.abandon(Protocol.AIRPLAY, "AIRPLAY-1"))
        assertEquals(FocusHolder(Protocol.AIRPLAY, "AIRPLAY-2"), arbiter.current)
    }

    @Test
    fun `abandon by the preempted protocol does not clear the new owner`() {
        val arbiter = AudioFocusArbiter()
        arbiter.request(Protocol.AIRPLAY, "AIRPLAY-1")
        arbiter.request(Protocol.DLNA, "DLNA-2")

        assertFalse(arbiter.abandon(Protocol.AIRPLAY, "AIRPLAY-1"))
        assertEquals(FocusHolder(Protocol.DLNA, "DLNA-2"), arbiter.current)
    }

    @Test
    fun `abandon when idle returns false`() {
        assertFalse(AudioFocusArbiter().abandon(Protocol.DLNA, "DLNA-1"))
    }

    @Test
    fun `clear drops the holder and returns it`() {
        val arbiter = AudioFocusArbiter()
        arbiter.request(Protocol.CAST, "CAST-1")

        assertEquals(FocusHolder(Protocol.CAST, "CAST-1"), arbiter.clear())
        assertNull(arbiter.current)
        assertNull(arbiter.clear())
    }

    @Test
    fun `a released protocol can take focus again afterwards`() {
        val arbiter = AudioFocusArbiter()
        arbiter.request(Protocol.AIRPLAY, "AIRPLAY-1")
        assertTrue(arbiter.abandon(Protocol.AIRPLAY, "AIRPLAY-1"))
        val grant = arbiter.request(Protocol.AIRPLAY, "AIRPLAY-2")
        assertNull(grant.preempted)
        assertEquals(FocusHolder(Protocol.AIRPLAY, "AIRPLAY-2"), arbiter.current)
    }
}
