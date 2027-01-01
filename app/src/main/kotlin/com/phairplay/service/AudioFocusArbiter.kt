package com.phairplay.service

/**
 * Identifies the cast session that currently owns audio focus.
 *
 * WHY a session id in addition to the protocol: a receiver emits state changes on its
 * own threads (AirPlay teardown is asynchronous), so the "old" session of a protocol can
 * report its end *after* a newer session of the same protocol has already started. The
 * id lets [AudioFocusArbiter.abandon] ignore that stale end instead of dropping the new
 * owner's focus.
 */
data class FocusHolder(val protocol: Protocol, val sessionId: String)

/** Result of [AudioFocusArbiter.request]: the new holder plus the session it displaces. */
data class FocusGrant(val holder: FocusHolder, val preempted: FocusHolder?)

/**
 * Pure state machine for cross-protocol audio arbitration (T-12).
 *
 * WHY: AirPlay, DLNA and Cast each had their own player and nothing stopped two of them
 * from playing at once — a mirror session kept running behind a DLNA cast, both writing
 * to the audio output (and taking the same hardware decoder). The policy is "the latest
 * session wins": a new protocol takes focus and the previous owner is reported as
 * [FocusGrant.preempted] so the service can stop it; when the owner ends, focus is
 * released and the system audio focus is abandoned.
 *
 * A newer session of the SAME protocol supersedes the older one inside that receiver, so
 * it is not reported as preempted (stopping the receiver would kill the new session).
 *
 * All methods are main-thread in production; the class itself is thread-agnostic.
 */
class AudioFocusArbiter {

    /** Current owner, or null when nothing is playing. */
    var current: FocusHolder? = null
        private set

    /**
     * Grants focus to [protocol]/[sessionId], displacing the current owner if it is a
     * different protocol. Same-protocol replacement is silent ([FocusGrant.preempted] null).
     */
    fun request(protocol: Protocol, sessionId: String): FocusGrant {
        val previous = current
        val holder = FocusHolder(protocol, sessionId)
        current = holder
        val preempted = previous?.takeIf { it.sessionId != sessionId && it.protocol != protocol }
        return FocusGrant(holder, preempted)
    }

    /**
     * Releases focus only when [protocol]/[sessionId] still owns it.
     *
     * @return true when the focus was actually released (the caller should then abandon
     *   the system audio focus); false for a stale session or a non-owner.
     */
    fun abandon(protocol: Protocol, sessionId: String): Boolean {
        val holder = current ?: return false
        if (holder.protocol != protocol || holder.sessionId != sessionId) return false
        current = null
        return true
    }

    /** Drops whatever owns the focus (service stop / restart); returns the released holder. */
    fun clear(): FocusHolder? {
        val holder = current
        current = null
        return holder
    }
}
