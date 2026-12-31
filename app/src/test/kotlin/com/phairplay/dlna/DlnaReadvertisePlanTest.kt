package com.phairplay.dlna

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * DlnaReadvertisePlanTest — decision table for DLNA re-advertisement (T-15).
 *
 * WHY: the renderer has to announce only when its description server serves, again after
 * a network loss, and with the address the box has now.
 */
class DlnaReadvertisePlanTest {

    @Test
    fun `no address waits for the network even when the server is down`() {
        assertEquals(
            DlnaReadvertisePlan.Action.WAIT_FOR_NETWORK,
            DlnaReadvertisePlan.decide(null, "192.168.10.11", true)
        )
        assertEquals(
            DlnaReadvertisePlan.Action.WAIT_FOR_NETWORK,
            DlnaReadvertisePlan.decide("  ", "192.168.10.11", true)
        )
        assertEquals(
            DlnaReadvertisePlan.Action.WAIT_FOR_NETWORK,
            DlnaReadvertisePlan.decide(null, null, false)
        )
    }

    @Test
    fun `already advertising the current address needs nothing`() {
        assertEquals(
            DlnaReadvertisePlan.Action.NONE,
            DlnaReadvertisePlan.decide("192.168.10.11", "192.168.10.11", true)
        )
    }

    @Test
    fun `first start announces on the current address`() {
        assertEquals(
            DlnaReadvertisePlan.Action.REBROADCAST,
            DlnaReadvertisePlan.decide("192.168.10.11", null, true)
        )
    }

    @Test
    fun `recovery after a network loss re-announces on the same address`() {
        // On network loss the advertiser clears advertisedIp; the address may be unchanged.
        assertEquals(
            DlnaReadvertisePlan.Action.REBROADCAST,
            DlnaReadvertisePlan.decide("192.168.10.11", null, true)
        )
    }

    @Test
    fun `address change re-announces with the new address`() {
        assertEquals(
            DlnaReadvertisePlan.Action.REBROADCAST,
            DlnaReadvertisePlan.decide("192.168.10.22", "192.168.10.11", true)
        )
    }

    @Test
    fun `dead description server is rebuilt before announcing`() {
        assertEquals(
            DlnaReadvertisePlan.Action.REBUILD_SERVER_AND_REBROADCAST,
            DlnaReadvertisePlan.decide("192.168.10.11", null, false)
        )
        assertEquals(
            DlnaReadvertisePlan.Action.REBUILD_SERVER_AND_REBROADCAST,
            DlnaReadvertisePlan.decide("192.168.10.11", "192.168.10.11", false)
        )
    }
}
