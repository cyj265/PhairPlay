package com.phairplay.dlna

/**
 * DlnaReadvertisePlan — decides what the DLNA renderer has to do after a network change.
 *
 * WHY: two field defects motivated this decision table (T-15 / upstream `1384548`, `6c35b6f`):
 *  1. The renderer used to announce SSDP before its description server was bound — a control
 *     point that found the device in that window got a LOCATION nothing served.
 *  2. After a network loss the renderer was never re-announced (the network callback was
 *     one-shot and only used when the box had no IP at start), and the LOCATION still named
 *     the old address.
 *
 * The decision is a pure function so it can be unit-tested on the JVM without Android or
 * socket dependencies.
 */
internal object DlnaReadvertisePlan {

    /** What the caller has to do for the current network state. */
    enum class Action {
        /** No LAN IPv4 yet — wait for the next network callback. */
        WAIT_FOR_NETWORK,
        /** The renderer is already advertising the current address — nothing to do. */
        NONE,
        /** Re-announce on the existing description server (the server still serves). */
        REBROADCAST,
        /** The description server is gone — rebuild it first, then announce. */
        REBUILD_SERVER_AND_REBROADCAST,
    }

    /**
     * @param currentIp           LAN IPv4 the box has right now, or null/blank when there is none.
     * @param advertisedIp        IPv4 the current SSDP advertisement was started with; null
     *                            when the renderer is not advertising (never started, or stopped
     *                            after a network loss).
     * @param descriptionServing  true when the HTTP description server is bound and running.
     */
    fun decide(
        currentIp: String?,
        advertisedIp: String?,
        descriptionServing: Boolean,
    ): Action {
        if (currentIp.isNullOrBlank()) return Action.WAIT_FOR_NETWORK
        if (!descriptionServing) return Action.REBUILD_SERVER_AND_REBROADCAST
        if (advertisedIp.isNullOrBlank() || advertisedIp != currentIp) return Action.REBROADCAST
        return Action.NONE
    }
}
