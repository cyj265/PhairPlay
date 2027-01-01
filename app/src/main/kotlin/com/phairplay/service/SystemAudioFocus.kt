package com.phairplay.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import com.phairplay.util.Logger

/**
 * Seam over [AudioManager] audio focus so [AudioFocusCoordinator] is unit-testable.
 *
 * Kept deliberately narrow: the coordinator only needs "request permanent music focus and
 * tell me if someone else takes it" and "abandon".
 */
interface SystemAudioFocus {
    /** Requests permanent media focus; [onLoss] fires when another app takes it for good. */
    fun request(onLoss: () -> Unit): Boolean

    /** Abandons focus previously requested with [request] (no-op when not held). */
    fun abandon()
}

/**
 * Android implementation: [AudioFocusRequest] on API 26+, legacy helper below.
 *
 * Only a permanent [AudioManager.AUDIOFOCUS_LOSS] is treated as a loss: transient losses
 * (a notification sound, a system prompt) and duck requests are ignored so a TV box's
 * system noises never cut a cast short.
 */
class AndroidSystemAudioFocus(context: Context) : SystemAudioFocus {

    private val manager: AudioManager? = context.applicationContext
        .getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var listener: AudioManager.OnAudioFocusChangeListener? = null

    override fun request(onLoss: () -> Unit): Boolean {
        val am = manager ?: return false
        val l = listener ?: AudioManager.OnAudioFocusChangeListener { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    Logger.i("AudioFocus: 系统音频焦点被占用（LOSS）")
                    onLoss()
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ->
                    Logger.d("AudioFocus: 系统音频焦点暂时丢失（忽略）")
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK ->
                    Logger.d("AudioFocus: 系统请求压低音量（忽略）")
                AudioManager.AUDIOFOCUS_GAIN -> Logger.d("AudioFocus: 系统音频焦点恢复")
            }
        }.also { listener = it }
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener(l)
                .build()
                .also { focusRequest = it }
            am.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(l, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
        val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        Logger.d("AudioFocus: 系统音频焦点请求结果=${if (granted) "授予" else "拒绝($result)"}")
        return granted
    }

    override fun abandon() {
        val am = manager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { am.abandonAudioFocusRequest(it) }
        } else {
            listener?.let { am.abandonAudioFocus(it) }
        }
    }
}
