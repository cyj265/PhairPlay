package com.phairplay.airplay

import android.content.Context
import com.phairplay.airplay.handshake.PairingKeys
import com.phairplay.util.NetworkUtils

/**
 * T-14: the mDNS payloads for the two AirPlay services, shared by the system
 * [android.net.nsd.NsdManager] registration in [MdnsService] and the supplementary
 * interface responder ([AirPlayMdnsResponder]). Keeping one source for the TXT maps and
 * names means the records announced on an extra interface (Ethernet next to Wi-Fi) can
 * never drift from the ones NsdManager publishes on the default interface.
 */
internal object AirPlayMdnsSpec {
    const val SERVICE_AIRPLAY = "_airplay._tcp"
    const val SERVICE_RAOP = "_raop._tcp"
    const val SERVICES_META = "_services._dns-sd._udp"

    /**
     * Host name Android's mdnsd puts in its SRV records; the supplementary responder uses
     * the same target so both interfaces resolve one host name (only the A record differs).
     */
    const val HOST = "Android.local"

    /** AirPlay RTSP port — must match [MdnsService.AIRPLAY_PORT] (7000). */
    const val PORT = MdnsService.AIRPLAY_PORT

    /**
     * AirPlay feature bitmask: screen mirroring, video and audio support.
     * Single 32-bit word on purpose — a second word would mark the receiver as AirPlay 2,
     * whose buffered audio stream is FairPlay-2 encrypted (see MdnsService).
     */
    const val FEATURES = "0x527FFFF7"

    /** Pretend to be a classic AirPlay 1 receiver (AppleTV3,1) — see MdnsService. */
    const val MODEL = "AppleTV3,1"

    /** AirPlay server version — matches a real Apple TV for maximum compatibility. */
    const val SERVER_VERSION = "220.68"

    /** `_airplay._tcp` TXT records. */
    fun airPlayTxt(context: Context): Map<String, String> = linkedMapOf(
        "deviceid" to NetworkUtils.getAdvertisedMac(context),
        "features" to FEATURES,
        "model" to MODEL,
        "srcvers" to SERVER_VERSION,
        "vv" to "2",
        "pi" to NetworkUtils.getPersistentUuid(context),
        "flags" to "0x4",
        "pk" to PairingKeys.get(context).edPublic.toHex(),
        "pw" to "0"
    )

    /** `_raop._tcp` TXT records (audio stream description + pairing key). */
    fun raopTxt(context: Context): Map<String, String> = linkedMapOf(
        "cn" to "0,1,3",
        "da" to "true",
        "et" to "0,3,5",
        "md" to "0,1,2",
        "sv" to "false",
        "tp" to "UDP",
        "vn" to "3",
        "vs" to SERVER_VERSION,
        "am" to MODEL,
        "sr" to "44100",
        "ss" to "16",
        "ch" to "2",
        "ek" to "1",
        "txtvers" to "1",
        "sf" to "0x4",
        "pk" to PairingKeys.get(context).edPublic.toHex(),
        "pw" to "false"
    )

    /** Lowercase hex, no separators — the form senders expect for TXT `pk`. */
    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
