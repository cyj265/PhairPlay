package com.phairplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MdnsServiceNameTest — unit tests for the mDNS instance-name rules (issue #23).
 *
 * WHY: On Android 14 the platform registers its own service under the device name and the
 * mDNS daemon checks instance names across all service types. The ` (AirPlay)` suffix, the
 * numbered retry names and the 63-octet limit are the rules that keep the receiver visible.
 */
class MdnsServiceNameTest {

    @Test
    fun `maximum length is 63`() {
        assertEquals(63, MdnsServiceName.MAX_LENGTH)
    }

    @Test
    fun `airplay name carries the suffix`() {
        assertEquals(
            "Living Room TV (AirPlay)",
            MdnsServiceName.airPlayInstanceName("Living Room TV")
        )
    }

    @Test
    fun `airplay name is never the bare device name`() {
        val deviceName = "XGIMI MoGo 3 Pro"

        val result = MdnsServiceName.airPlayInstanceName(deviceName)

        assertNotEquals("The advertised name must differ from the device name", deviceName, result)
        assertTrue("The device name must stay readable", result.startsWith(deviceName))
    }

    @Test
    fun `each attempt gets its own name`() {
        val first = MdnsServiceName.airPlayInstanceName("Living Room TV", attempt = 0)
        val second = MdnsServiceName.airPlayInstanceName("Living Room TV", attempt = 1)
        val third = MdnsServiceName.airPlayInstanceName("Living Room TV", attempt = 2)

        assertEquals("Living Room TV (AirPlay)", first)
        assertEquals("Living Room TV (AirPlay 2)", second)
        assertEquals("Living Room TV (AirPlay 3)", third)
        assertEquals(3, setOf(first, second, third).size)
    }

    @Test
    fun `negative attempt falls back to the plain suffix`() {
        assertEquals("TV (AirPlay)", MdnsServiceName.airPlayInstanceName("TV", attempt = -1))
    }

    @Test
    fun `airplay name with a long device name stays inside the limit`() {
        val result = MdnsServiceName.airPlayInstanceName("A".repeat(200))

        assertEquals(MdnsServiceName.MAX_LENGTH, result.length)
        assertTrue(
            "The suffix must survive the truncation, but was: $result",
            result.endsWith(MdnsServiceName.AIRPLAY_SUFFIX)
        )
    }

    @Test
    fun `airplay name with a long chinese name stays within 63 utf8 octets`() {
        val result = MdnsServiceName.airPlayInstanceName("电".repeat(60))

        assertTrue(
            "UTF-8 size must stay within 63 octets, but was ${result.toByteArray(Charsets.UTF_8).size}",
            result.toByteArray(Charsets.UTF_8).size <= MdnsServiceName.MAX_LENGTH
        )
        assertEquals("电".repeat(17) + MdnsServiceName.AIRPLAY_SUFFIX, result)
    }

    @Test
    fun `blank device name yields the bare suffix without a leading space`() {
        assertEquals("(AirPlay)", MdnsServiceName.airPlayInstanceName("   "))
    }

    @Test
    fun `raop name keeps the required format`() {
        assertEquals(
            "AABBCCDDEEFF@Living Room TV (AirPlay)",
            MdnsServiceName.raopInstanceName("AABBCCDDEEFF", "Living Room TV")
        )
    }

    @Test
    fun `raop name with a long device name stays inside the limit`() {
        val result = MdnsServiceName.raopInstanceName("AABBCCDDEEFF", "A".repeat(200))

        assertEquals(MdnsServiceName.MAX_LENGTH, result.length)
        assertTrue(result.startsWith("AABBCCDDEEFF@"))
    }

    @Test
    fun `raop name carries the same device part as the airplay name`() {
        val airPlay = MdnsServiceName.airPlayInstanceName("Living Room TV")
        val raop = MdnsServiceName.raopInstanceName("AABBCCDDEEFF", "Living Room TV")

        assertEquals(airPlay, raop.substringAfter("@"))
    }
}
