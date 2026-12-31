package com.phairplay.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SafeBitmapDecoderTest — pins the budget rules of the picture decoder (SEC-02).
 *
 * NOTE: only the pure arithmetic is tested here. `BitmapFactory` is Android framework
 * code and is not available in the JVM test module, so [SafeBitmapDecoder.decode]
 * itself is covered by device verification (AirPlay /photo and artwork).
 */
class SafeBitmapDecoderTest {

    @Test
    fun `full HD and 4K pictures are inside the limits`() {
        assertTrue(SafeBitmapDecoder.isWithinLimits(1920, 1080))
        assertTrue(SafeBitmapDecoder.isWithinLimits(3840, 2160))
    }

    @Test
    fun `a picture beyond the edge limit is refused`() {
        assertFalse(SafeBitmapDecoder.isWithinLimits(8000, 6000))
        assertFalse(SafeBitmapDecoder.isWithinLimits(4097, 100))
        assertFalse(SafeBitmapDecoder.isWithinLimits(100, 4097))
    }

    @Test
    fun `the exact edge boundary is accepted`() {
        assertTrue(SafeBitmapDecoder.isWithinLimits(4096, 1))
        assertTrue(SafeBitmapDecoder.isWithinLimits(4096, 4096))
        assertFalse(SafeBitmapDecoder.isWithinLimits(4096, 4097))
    }

    @Test
    fun `a decompression bomb is refused`() {
        // 20000 × 20000 would decode to 1.6 GB as ARGB_8888.
        assertFalse(SafeBitmapDecoder.isWithinLimits(20000, 20000))
        // Overflow check: width * height must not wrap an Int.
        assertFalse(SafeBitmapDecoder.isWithinLimits(100000, 100000))
    }

    @Test
    fun `zero or negative dimensions are refused`() {
        assertFalse(SafeBitmapDecoder.isWithinLimits(0, 0))
        assertFalse(SafeBitmapDecoder.isWithinLimits(0, 1080))
        assertFalse(SafeBitmapDecoder.isWithinLimits(1920, 0))
        assertFalse(SafeBitmapDecoder.isWithinLimits(-1, 1080))
        assertFalse(SafeBitmapDecoder.isWithinLimits(1920, -1))
    }

    @Test
    fun `invalid budgets refuse everything`() {
        assertFalse(SafeBitmapDecoder.isWithinLimits(100, 100, maxEdge = 0))
        assertFalse(SafeBitmapDecoder.isWithinLimits(100, 100, maxPixels = 0))
    }

    @Test
    fun `pixel budget binds when the edge budget allows it`() {
        // 4000 × 4000 is inside the edge limit but above 512 × 512 pixels.
        assertTrue(SafeBitmapDecoder.isWithinLimits(4000, 4000))
        assertFalse(SafeBitmapDecoder.isWithinLimits(4000, 4000, maxEdge = 4000, maxPixels = 512 * 512))
    }

    @Test
    fun `inSampleSize is one when no downsampling is needed`() {
        assertEquals(1, SafeBitmapDecoder.calculateInSampleSize(1920, 1080, 4096))
        assertEquals(1, SafeBitmapDecoder.calculateInSampleSize(512, 256, 512))
        assertEquals(1, SafeBitmapDecoder.calculateInSampleSize(0, 1080, 4096))
        assertEquals(1, SafeBitmapDecoder.calculateInSampleSize(1920, 1080, 0))
    }

    @Test
    fun `inSampleSize halves until the next step would fall below the edge`() {
        assertEquals(2, SafeBitmapDecoder.calculateInSampleSize(1024, 512, 512))
        assertEquals(4, SafeBitmapDecoder.calculateInSampleSize(3000, 2000, 512))
        assertEquals(4, SafeBitmapDecoder.calculateInSampleSize(20000, 20000, 4096))
        assertEquals(2, SafeBitmapDecoder.calculateInSampleSize(4096, 2160, 2048))
    }
}
