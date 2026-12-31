package com.phairplay.airplay.handshake

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Bplist00DeviceTest — on-device check that the binary plist path of [PlistCodec] works on the
 * real Android runtime (D8/R8) without dd-plist's binary reader.
 *
 * WHY on device: the JVM unit tests run on the desktop JVM and cannot catch a missing desugared
 * synthetic class inside the APK — the exact failure Bplist00Decoder replaces.
 */
@RunWith(AndroidJUnit4::class)
class Bplist00DeviceTest {

    @Test
    fun binaryPlistFromSetupRoundTripsOnDevice() {
        val ekey = ByteArray(16) { (it * 3).toByte() }
        val map = mapOf(
            "name" to "客厅电视盒子",
            "features" to 0x5A7FFFF7L,
            "ekey" to ekey,
            "streams" to listOf(
                mapOf("type" to 110L, "dataPort" to 7100L, "streamConnectionID" to 12345L)
            )
        )
        val bytes = PlistCodec.encode(map)
        assertTrue("encoder must produce bplist00", Bplist00Decoder.isBinary(bytes))

        val decoded = PlistCodec.decode(bytes)
        assertEquals("客厅电视盒子", decoded["name"])
        assertEquals(0x5A7FFFF7L, decoded["features"])
        assertArrayEquals(ekey, decoded["ekey"] as ByteArray)
        @Suppress("UNCHECKED_CAST")
        val streams = decoded["streams"] as List<Map<String, Any?>>
        assertEquals(110L, streams[0]["type"])
        assertEquals(7100L, streams[0]["dataPort"])
    }
}
