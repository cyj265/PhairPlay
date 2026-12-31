package com.phairplay.dlna

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/**
 * Stops ExoPlayer's own retry loop for connection-level failures.
 *
 * A refused or timed-out TCP connect means the endpoint is unreachable; retrying
 * the same URL only multiplies the connect timeout (10 s x attempts) while the
 * control point keeps seeing PLAYING/OK. Returning [C.TIME_UNSET] from
 * [getRetryDelayMsFor] makes the player surface the error at once, so the
 * receiver can report STOPPED/ERROR_OCCURRED and tell the user why. Read stalls
 * and HTTP/parsing errors still use the default retry policy.
 */
internal class SourceConnectionErrorPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(
        loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo
    ): Long {
        if (isConnectionFailure(loadErrorInfo.exception)) return C.TIME_UNSET
        return super.getRetryDelayMsFor(loadErrorInfo)
    }

    companion object {
        /** True when a media3 [PlaybackException] means the endpoint itself is unreachable. */
        fun isConnectFailure(error: PlaybackException): Boolean =
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT

        internal fun isConnectionFailure(error: Throwable?): Boolean {
            var t = error
            var depth = 0
            while (t != null && depth < 8) {
                if (t is java.net.ConnectException) return true
                if (t is java.net.NoRouteToHostException) return true
                if (t is java.net.SocketTimeoutException &&
                    t.message?.contains("connect", ignoreCase = true) == true
                ) {
                    return true
                }
                t = t.cause
                depth++
            }
            return false
        }
    }
}
