package com.phairplay.ui

import android.app.Activity
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.view.WindowManager
import com.phairplay.util.DebugLog

/**
 * ScreenAwakeController — keeps the display awake while a cast is on screen (T-13).
 *
 * WHY both the window flag and a MediaSession: [WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON]
 * stops the CPU from sleeping, but some TV launchers run their screensaver off
 * MediaSessionManager and ignore the flag (v86 / A4). Every cast surface needs both — before
 * this controller only the DLNA player had them, and AirPlay mirroring, photos and the
 * audio-only card still let the screen dim.
 *
 * All methods are main-thread only and idempotent.
 */
class ScreenAwakeController(private val activity: Activity) {

    private var session: MediaSession? = null
    private var sessionPlaying = false

    /** True while this controller holds the display awake. */
    var isAwake: Boolean = false
        private set

    /**
     * Adds/clears FLAG_KEEP_SCREEN_ON and creates/releases the screensaver-blocking
     * MediaSession.
     */
    fun setAwake(awake: Boolean) {
        if (awake == isAwake) return
        isAwake = awake
        if (awake) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            ensureSession()
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            releaseSession()
        }
    }

    /**
     * Publishes play/pause to the system so the TV's screensaver logic sees an active
     * playback. Edge-triggered: setPlaybackState is not free and this runs at 2 Hz.
     */
    fun setPlaying(playing: Boolean) {
        val s = session ?: return
        if (playing == sessionPlaying) return
        sessionPlaying = playing
        runCatching {
            s.setPlaybackState(
                PlaybackState.Builder()
                    .setState(
                        if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                        PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                        1f
                    )
                    .build()
            )
        }
    }

    private fun ensureSession() {
        if (session != null) return
        runCatching {
            session = MediaSession(activity, "PhairPlay").apply { isActive = true }
        }.onFailure { err ->
            // Losing the session only costs the screensaver protection;
            // FLAG_KEEP_SCREEN_ON keeps working.
            DebugLog.log("UI", "MediaSession 创建失败（屏保防护降级）：${err.message}")
        }
        sessionPlaying = false
    }

    private fun releaseSession() {
        runCatching { session?.release() }
        session = null
        sessionPlaying = false
    }
}
