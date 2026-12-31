package com.phairplay.dlna

/**
 * A position parked for the media item that owns it, applied once that item
 * reaches READY.
 *
 * [DlnaReceiver.runStart] used to clear the pending seek unconditionally, which
 * wiped the resume position parked by the UI whenever a pause outlived the 60 s
 * decoder-slot release. Binding the seek to its uri lets a start for that uri
 * keep it while a genuinely different item drops it.
 */
internal class PendingSeek {
    @Volatile
    private var uri: String? = null

    @Volatile
    private var ms: Long = -1L

    /** The parked position, or a negative value when nothing is parked. */
    val positionMs: Long get() = ms

    fun park(uri: String?, ms: Long) {
        this.uri = uri
        this.ms = ms
    }

    fun clear() {
        ms = -1L
        uri = null
    }

    /** Drops the seek only when it belongs to a different item than [uri]. */
    fun clearIfFromOtherThan(uri: String?) {
        if (this.uri != uri) clear()
    }
}
