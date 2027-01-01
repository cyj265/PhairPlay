package com.phairplay.service

import com.phairplay.util.Logger

/**
 * Service-level audio-focus coordinator (T-12).
 *
 * WHY: AirPlay, DLNA and Cast each own a player and nothing stopped two of them from
 * playing at once. This coordinator turns receiver state transitions into arbitration:
 * a protocol entering [ProtocolState.CONNECTED] requests focus, leaving it releases the
 * focus, and a new protocol that takes focus gets the previous owner stopped through
 * [onPreempt]. The system audio focus (another app playing music) is requested alongside
 * so the receiver behaves like any other media player.
 *
 * HOW: [AudioFocusArbiter] holds the pure policy; this class adds per-protocol session
 * ids, the Android [SystemAudioFocus] and logging. All methods are called on the main
 * thread — the receivers emit their state changes there.
 */
class AudioFocusCoordinator(
    private val systemFocus: SystemAudioFocus?,
    private val onPreempt: (FocusHolder) -> Unit,
) {
    private val arbiter = AudioFocusArbiter()

    /** Latest session id per protocol, so a stale end cannot release a newer session. */
    private val sessionByProtocol = mutableMapOf<Protocol, String>()
    private var sequence = 0L

    /** Holder currently owning focus, or null. */
    val currentHolder: FocusHolder? get() = arbiter.current

    /**
     * Maps a receiver state change to focus arbitration. Miracast is out of scope (T-12
     * covers AirPlay / DLNA / Cast); the other three share the single audio output.
     */
    fun onProtocolState(protocol: Protocol, state: ProtocolState) {
        if (protocol == Protocol.MIRACAST) return
        when (state) {
            ProtocolState.CONNECTED -> onSessionStarted(protocol)
            ProtocolState.ADVERTISING,
            ProtocolState.DISABLED,
            ProtocolState.ERROR -> onSessionEnded(protocol)
        }
    }

    /**
     * A receiver session started playing: request focus, then stop whoever held it before.
     *
     * The arbiter is updated BEFORE [onPreempt] runs: stopping the previous receiver can
     * synchronously report its own ADVERTISING state, whose [onSessionEnded] must already
     * see that it no longer owns the focus.
     */
    fun onSessionStarted(protocol: Protocol) {
        // Receivers re-emit CONNECTED during one session (DLNA does it on every transport
        // transition). Only a real change of owner starts a new focus session.
        if (arbiter.current?.protocol == protocol) {
            Logger.d("AudioFocus: ${protocol.name} 仍持有焦点，忽略重复的 CONNECTED")
            return
        }
        val sessionId = "${protocol.name}-${++sequence}"
        sessionByProtocol[protocol] = sessionId
        val grant = arbiter.request(protocol, sessionId)
        systemFocus?.request { onSystemFocusLost() }
        val preempted = grant.preempted
        if (preempted != null) {
            if (sessionByProtocol[preempted.protocol] == preempted.sessionId) {
                sessionByProtocol.remove(preempted.protocol)
            }
            Logger.i(
                "AudioFocus: ${protocol.name} 会话 $sessionId 获焦，" +
                    "要求先到的 ${preempted.protocol.name} 会话 ${preempted.sessionId} 停止"
            )
            onPreempt(preempted)
        } else {
            Logger.i("AudioFocus: ${protocol.name} 会话 $sessionId 获焦")
        }
    }

    /** A receiver session ended: release focus only if it is still the owner. */
    fun onSessionEnded(protocol: Protocol) {
        val sessionId = sessionByProtocol.remove(protocol) ?: return
        if (arbiter.abandon(protocol, sessionId)) {
            Logger.i("AudioFocus: ${protocol.name} 会话 $sessionId 结束，释放焦点")
            systemFocus?.abandon()
        } else {
            Logger.d("AudioFocus: ${protocol.name} 旧会话 $sessionId 结束（焦点已属其他协议，忽略）")
        }
    }

    /**
     * Another app took the system audio focus for good: stop the current session as well,
     * so the device does not keep decoding audio nobody is allowed to hear.
     */
    fun onSystemFocusLost() {
        val holder = arbiter.clear() ?: return
        sessionByProtocol.remove(holder.protocol)
        Logger.i("AudioFocus: 系统焦点丢失 → 停止 ${holder.protocol.name} 会话 ${holder.sessionId}")
        onPreempt(holder)
    }

    /** Service stop / restart: drop every session and abandon the system focus. */
    fun releaseAll() {
        sessionByProtocol.clear()
        val holder = arbiter.clear()
        systemFocus?.abandon()
        if (holder != null) {
            Logger.i("AudioFocus: 服务停止，释放 ${holder.protocol.name} 会话 ${holder.sessionId} 的焦点")
        }
    }
}
