package com.phairplay.util

import android.content.Context
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * NetworkDeviceIdTest — the device id that PhairPlay advertises (issue #23 / SEC-12).
 *
 * WHY: the device id is the `deviceid` in the mDNS TXT record and the `deviceID` in the
 * RTSP answers. The old placeholder `aa:bb:cc:dd:ee:ff` was the same on every device, so
 * two receivers in one network overwrote each other in the sender's pairing cache. The id
 * is now a random locally administered MAC generated once per installation.
 */
class NetworkDeviceIdTest {

    private val mockContext: Context = mockk(relaxed = true)
    private val mockPrefs: SharedPreferences = mockk(relaxed = true)
    private val mockEditor: SharedPreferences.Editor = mockk(relaxed = true)

    @Before
    fun setup() {
        every { mockContext.getSharedPreferences("phairplay_prefs", Context.MODE_PRIVATE) } returns mockPrefs
        every { mockPrefs.edit() } returns mockEditor
        every { mockEditor.putString(any(), any()) } returns mockEditor
    }

    @Test
    fun `generated device address has the mac address format`() {
        val mac = NetworkUtils.generateLocallyAdministeredMac()

        assertTrue(
            "MAC address should match format xx:xx:xx:xx:xx:xx but was: $mac",
            mac.matches(Regex("[0-9a-f]{2}(:[0-9a-f]{2}){5}"))
        )
    }

    @Test
    fun `generated device address is locally administered and unicast`() {
        repeat(20) {
            val first = NetworkUtils.generateLocallyAdministeredMac().take(2)
            val value = first.toInt(16)

            assertTrue(
                "The locally administered bit must be set, but the address started with $first",
                (value and 0x02) != 0
            )
            assertTrue(
                "The multicast bit must be clear, but the address started with $first",
                (value and 0x01) == 0
            )
        }
    }

    @Test
    fun `two generated addresses differ`() {
        val addresses = (1..50).map { NetworkUtils.generateLocallyAdministeredMac() }

        assertEquals("Every generated address must be unique", addresses.size, addresses.toSet().size)
    }

    @Test
    fun `advertised address is taken from the storage`() {
        val stored = "aa:bb:cc:dd:ee:01"
        every { mockPrefs.getString("phairplay_device_mac", null) } returns stored

        val mac = NetworkUtils.getAdvertisedMac(mockContext)

        assertEquals(stored, mac)
        verify(exactly = 0) { mockEditor.putString(any(), any()) }
    }

    @Test
    fun `first call generates and persists a locally administered address`() {
        every { mockPrefs.getString("phairplay_device_mac", null) } returns null

        val mac = NetworkUtils.getAdvertisedMac(mockContext)

        assertTrue("Generated address must be a MAC", mac.matches(Regex("[0-9a-f]{2}(:[0-9a-f]{2}){5}")))
        verify(exactly = 1) { mockEditor.putString("phairplay_device_mac", mac) }
        verify(exactly = 1) { mockEditor.apply() }
    }

    @Test
    fun `blank stored value is replaced`() {
        every { mockPrefs.getString("phairplay_device_mac", null) } returns ""

        val mac = NetworkUtils.getAdvertisedMac(mockContext)

        assertTrue(mac.isNotBlank())
        verify(exactly = 1) { mockEditor.putString("phairplay_device_mac", mac) }
    }
}
