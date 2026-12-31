package com.phairplay.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/**
 * SafeBitmapDecoder — decodes untrusted pictures without letting the TV run out of memory.
 *
 * WHY: a picture that is small on the wire can be enormous once decoded. The AirPlay
 * `/photo` payload may be up to 25 MB, yet a JPEG header announcing 20000 × 20000
 * decodes to 1.6 GB as ARGB_8888 and `BitmapFactory` allocates it before the caller
 * can inspect it (SEC-02). Album artwork has the same exposure. The decoder therefore
 * reads the header first (`inJustDecodeBounds`), checks it against a budget, and only
 * then decodes with an `inSampleSize` and RGB_565 (half the memory).
 *
 * The two decision rules are pure functions so they can be unit-tested off-device.
 */
object SafeBitmapDecoder {

    /** Longest edge (pixels) a decoded picture may have. 4K TVs cannot show more. */
    const val MAX_EDGE_PX = 4096

    /** Total pixel budget; the second independent line of defence (4096 × 4096). */
    const val MAX_PIXELS = MAX_EDGE_PX * MAX_EDGE_PX

    /** Returns true when a [width] × [height] picture is inside the decode budget. */
    fun isWithinLimits(
        width: Int,
        height: Int,
        maxEdge: Int = MAX_EDGE_PX,
        maxPixels: Int = MAX_PIXELS
    ): Boolean {
        // A header that failed to parse reports -1; a zero-sized picture is useless.
        if (width <= 0 || height <= 0) return false
        if (maxEdge <= 0 || maxPixels <= 0) return false
        if (width > maxEdge || height > maxEdge) return false
        // Long arithmetic: 100000 × 100000 overflows Int and would pass the check.
        if (width.toLong() * height.toLong() > maxPixels.toLong()) return false
        return true
    }

    /**
     * Power-of-two `inSampleSize` so the longest edge stays near [maxEdge].
     *
     * `inSampleSize` is applied before pixels are allocated: 4 keeps every fourth
     * pixel and divides the memory need by sixteen.
     */
    fun calculateInSampleSize(width: Int, height: Int, maxEdge: Int): Int {
        if (width <= 0 || height <= 0 || maxEdge <= 0) return 1
        var sampleSize = 1
        var longestEdge = maxOf(width, height)
        while (longestEdge / 2 >= maxEdge) {
            longestEdge /= 2
            sampleSize *= 2
        }
        return sampleSize
    }

    /**
     * Decodes [bytes] within the budget, or returns null when the payload is not a
     * picture or announces a size beyond [maxEdge] / [MAX_PIXELS].
     *
     * @param maxEdge longest edge a payload may announce to be accepted.
     * @param sampleEdge edge to downsample to; defaults to [maxEdge]. Cover art passes
     *                   a small value (e.g. 512) so a legitimate large cover is still
     *                   decoded, just at a fraction of the memory.
     *
     * Both `BitmapFactory` calls are wrapped: the payload is untrusted, and a single
     * hostile picture must not take the receiver down with an `OutOfMemoryError`.
     */
    fun decode(
        bytes: ByteArray,
        maxEdge: Int = MAX_EDGE_PX,
        sampleEdge: Int = maxEdge
    ): Bitmap? {
        if (bytes.isEmpty() || maxEdge <= 0 || sampleEdge <= 0) return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
        if (!isWithinLimits(bounds.outWidth, bounds.outHeight, maxEdge)) return null

        val options = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, sampleEdge)
            // 16 bits per pixel: the picture is shown on a screen, alpha is not worth 2× RAM.
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }.getOrNull()
    }
}
