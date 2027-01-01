package com.phairplay.airplay

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.phairplay.service.ProtocolState
import com.phairplay.util.Logger
import com.phairplay.util.NetworkUtils

/**
 * MdnsService — Advertises PhairPlay as an AirPlay 2 receiver on the local network.
 *
 * WHY: For macOS/iOS to show PhairPlay in the AirPlay menu, the device must announce
 * itself using mDNS (Multicast DNS, the same protocol as Apple's Bonjour).
 * Without this advertisement, no sender would know PhairPlay exists.
 *
 * HOW: Registers two mDNS services using Android's [NsdManager]:
 * - `_airplay._tcp` — main AirPlay service with feature flags and device info
 * - `_raop._tcp`    — audio streaming service (required even for screen mirroring)
 *
 * Both services use port [AIRPLAY_PORT] (7000), which is where [RtspHandler] listens.
 *
 * The service name shown in AirPlay pickers is determined by [displayNameOverride]:
 * - If set: uses the user-configured name from Settings
 * - If blank/null: falls back to [NetworkUtils.getDeviceName]
 *
 * State changes are reported via [onStateChange] callback.
 *
 * Example:
 *   val mdns = MdnsService(context, onStateChange = { state -> /* update UI */ })
 *   mdns.start(displayNameOverride = "Living Room TV")
 *   mdns.stop()
 *   mdns.restart(displayNameOverride = "Living Room TV")
 */
class MdnsService(
    private val context: Context,
    private val onStateChange: (ProtocolState) -> Unit = {},
    /**
     * Called with the actual mDNS service name after registration completes.
     *
     * Android's NsdManager resolves name collisions automatically: if another device
     * on the network is already registered as "PhairPlay", Android will register us as
     * "PhairPlay (2)" instead. The [onActualNameRegistered] callback delivers the name
     * that was actually registered (which may differ from the requested name).
     *
     * The caller can use this to update the UI (e.g., show "Registered as: PhairPlay (2)")
     * or log the divergence for debugging.
     *
     * Only the `_airplay._tcp` service name is reported (not the `_raop._tcp` name,
     * which has a MAC address prefix and is not shown to users).
     */
    private val onActualNameRegistered: (String) -> Unit = {}
) {

    // Android's built-in mDNS manager — handles multicast registration
    private val nsdManager: NsdManager =
        context.getSystemService(Context.NSD_SERVICE) as NsdManager

    // Listeners track registration state; held to enable unregistration later
    private var airPlayListener: NsdManager.RegistrationListener? = null
    private var raopListener: NsdManager.RegistrationListener? = null

    // Count of how many services have confirmed registration.
    // Only when both reach 2 do we emit ProtocolState.ADVERTISING.
    @Volatile
    private var registeredCount = 0

    // Guard against double-start
    @Volatile
    private var isStarted = false

    // T-14: extra-interface responder for LAN adapters NsdManager does not advertise on.
    private var supplement: AirPlayMdnsResponder? = null
    // Instance names actually registered (NsdManager may suffix " (2)" on a collision).
    @Volatile private var airPlayInstance: String? = null
    @Volatile private var raopInstance: String? = null

    /**
     * True while the two services are registered.
     *
     * Callers that used to call [restart] after every session (the unregister/register pair raced
     * the previous registration and leaked duplicate NSD entries) can use this to re-advertise
     * only when advertising actually stopped.
     */
    val isAdvertising: Boolean get() = isStarted

    /**
     * Starts mDNS advertising.
     *
     * Registers both the `_airplay._tcp` and `_raop._tcp` services.
     * The device will appear in the macOS/iOS AirPlay menu within ~1-3 seconds.
     *
     * Idempotent: calling it twice without [stop] in between is a no-op.
     *
     * @param displayNameOverride User-configured display name from Settings.
     *   Pass `null` or blank to use the Android system device name.
     */
    fun start(displayNameOverride: String? = null) {
        if (isStarted) {
            Logger.w("MdnsService.start() called but already registered — ignoring")
            return
        }
        isStarted = true
        registeredCount = 0

        val effectiveName = resolveDisplayName(displayNameOverride)
        Logger.i("Starting mDNS advertising as '$effectiveName'")

        // T-14: additionally answer on LAN interfaces mdnsd does not cover (the other of
        // Ethernet / Wi-Fi when both are up); the NsdManager registration below is unchanged.
        val macHex = NetworkUtils.getAdvertisedMac(context).replace(":", "").uppercase()
        val airPlayName = MdnsServiceName.airPlayInstanceName(effectiveName, 0)
        val raopName = MdnsServiceName.raopInstanceName(macHex, effectiveName)
        airPlayInstance = airPlayName
        raopInstance = raopName
        supplement = AirPlayMdnsResponder(context, airPlayName, raopName).also { it.start() }
        registerAirPlayService(effectiveName, attempt = 0)
        registerRaopService(effectiveName)
    }

    /**
     * Stops mDNS advertising.
     *
     * Unregisters both mDNS services. The device disappears from sender pickers
     * within ~5-10 seconds (mDNS goodbye packet sent immediately, but senders cache briefly).
     *
     * Safe to call even if [start] was never called.
     */
    fun stop() {
        Logger.i("Stopping mDNS advertising")
        try {
            airPlayListener?.let { nsdManager.unregisterService(it) }
            raopListener?.let { nsdManager.unregisterService(it) }
        } catch (e: Exception) {
            // Unregistration errors are non-fatal: service will expire via mDNS TTL
            Logger.e("Error unregistering mDNS services (non-fatal)", e)
        } finally {
            airPlayListener = null
            raopListener = null
            registeredCount = 0
            isStarted = false
            supplement?.stop()
            supplement = null
            airPlayInstance = null
            raopInstance = null
            onStateChange(ProtocolState.DISABLED)
        }
    }

    /**
     * Restarts mDNS advertising.
     *
     * Used after a streaming session ends to immediately re-advertise the device
     * in sender pickers.
     *
     * @param displayNameOverride Updated display name, if changed in Settings.
     */
    fun restart(displayNameOverride: String? = null) {
        Logger.d("Restarting mDNS advertising")
        stop()
        start(displayNameOverride)
    }

    // ─── Private helpers ─────────────────────────────────────────────────────

    /**
     * Determines the effective name to advertise.
     * Uses [override] if non-blank; otherwise reads from the Android system.
     */
    private fun resolveDisplayName(override: String?): String {
        val trimmed = override?.trim() ?: ""
        return if (trimmed.isNotEmpty()) trimmed else NetworkUtils.getDeviceName(context)
    }

    /**
     * Registers the `_airplay._tcp` mDNS service.
     *
     * TXT records tell senders what features PhairPlay supports.
     * See TECHNICAL_SPEC.md §8 for bit-level breakdown of the `features` value.
     *
     * The instance name is `"<name> (AirPlay)"` (see [MdnsServiceName]) — never the bare
     * device name, which the platform itself may use (issue #23). On registration failure
     * the next numbered name is tried up to [MAX_REGISTRATION_ATTEMPTS] times in total.
     *
     * @param displayName The name shown in sender AirPlay pickers.
     * @param attempt Registration attempt, starting at 0.
     */
    private fun registerAirPlayService(displayName: String, attempt: Int) {
        val instanceName = MdnsServiceName.airPlayInstanceName(displayName, attempt)
        airPlayInstance = instanceName
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = instanceName
            serviceType = SERVICE_TYPE_AIRPLAY
            port = AIRPLAY_PORT

            // Core identity / pairing TXT records (shared with the T-14 supplement responder).
            AirPlayMdnsSpec.airPlayTxt(context).forEach { (k, v) -> setAttribute(k, v) }
        }

        airPlayListener = createRegistrationListener(
            serviceLabel = "_airplay._tcp",
            onRegisteredName = { actualName ->
                // Detect collision auto-renaming: NsdManager appended " (2)", " (3)", etc.
                if (actualName != instanceName) {
                    Logger.w("mDNS name collision detected: requested='$instanceName' " +
                             "actual='$actualName' — NsdManager resolved automatically")
                }
                airPlayInstance = actualName
                syncSupplementNames()
                onActualNameRegistered(actualName)
            },
            onSuccess = { incrementAndCheckBothRegistered() },
            onFailure = { onAirPlayRegistrationFailed(displayName, attempt) }
        )
        nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, airPlayListener!!)
    }

    /**
     * Handles a failed `_airplay._tcp` registration.
     *
     * WHY the name changes on every retry: a name that is already taken on the network stays
     * taken, so retrying the same name would keep the receiver invisible (issue #23).
     */
    private fun onAirPlayRegistrationFailed(displayName: String, attempt: Int) {
        if (!isStarted) return
        if (attempt + 1 < MAX_REGISTRATION_ATTEMPTS) {
            Logger.w("mDNS _airplay._tcp registration failed — retrying with attempt ${attempt + 2}")
            registerAirPlayService(displayName, attempt + 1)
        } else {
            isStarted = false
            onStateChange(ProtocolState.ERROR)
        }
    }

    /**
     * Keeps the T-14 extra-interface responder on the same instance names NsdManager
     * registered (it may rename on a collision), so both interfaces answer identically.
     */
    private fun syncSupplementNames() {
        val airPlay = airPlayInstance ?: return
        val raop = raopInstance ?: return
        supplement?.updateNames(airPlay, raop)
    }

    /**
     * Registers the `_raop._tcp` mDNS service.
     *
     * RAOP (Remote Audio Output Protocol) is the audio component of AirPlay.
     * macOS and iOS require it even for screen mirroring — not only for audio-only streams.
     *
     * RAOP service name format required by the AirPlay protocol:
     *   `"<MACADDRESS_NOCOLONS>@<DeviceName>"`
     *   e.g., `"AABBCCDDEEFF@Living Room TV"`
     *
     * @param displayName The device name portion of the RAOP service name.
     */
    private fun registerRaopService(displayName: String) {
        val macHex = NetworkUtils.getAdvertisedMac(context).replace(":", "").uppercase()

        // Required RAOP format "<MACADDRESS_NOCOLONS>@<DeviceName>", kept within the
        // DNS-SD label limit by MdnsServiceName.
        val raopName = MdnsServiceName.raopInstanceName(macHex, displayName)
        raopInstance = raopName
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = raopName
            serviceType = SERVICE_TYPE_RAOP
            port = AIRPLAY_PORT

            // RAOP stream/encryption TXT records (shared with the T-14 supplement responder).
            AirPlayMdnsSpec.raopTxt(context).forEach { (k, v) -> setAttribute(k, v) }
        }

        raopListener = createRegistrationListener(
            serviceLabel = "_raop._tcp",
            onRegisteredName = { actualName ->
                raopInstance = actualName
                syncSupplementNames()
            },
            onSuccess = { incrementAndCheckBothRegistered() },
            onFailure = {
                isStarted = false
                onStateChange(ProtocolState.ERROR)
            }
        )
        nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, raopListener!!)
    }

    /**
     * Emits [ProtocolState.ADVERTISING] only after both services have confirmed registration.
     * This prevents a brief "advertising" state where only one of the two required services
     * is live.
     */
    @Synchronized
    private fun incrementAndCheckBothRegistered() {
        registeredCount++
        if (registeredCount >= 2) {
            onStateChange(ProtocolState.ADVERTISING)
        }
    }

    /**
     * Creates an [NsdManager.RegistrationListener] with logging and callbacks.
     *
     * @param serviceLabel     Human-readable service type for log messages.
     * @param onRegisteredName Called with the actual registered service name (may differ from
     *   requested due to collision resolution). Pass null if the name is not user-visible.
     * @param onSuccess        Called on [onServiceRegistered].
     * @param onFailure        Called on [onRegistrationFailed].
     */
    private fun createRegistrationListener(
        serviceLabel: String,
        onRegisteredName: ((String) -> Unit)?,
        onSuccess: () -> Unit,
        onFailure: () -> Unit
    ): NsdManager.RegistrationListener {
        return object : NsdManager.RegistrationListener {

            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                // NsdManager may append " (2)" to resolve name conflicts.
                // Log the actual name so we can debug picker-visibility issues.
                Logger.i("mDNS registered: $serviceLabel as '${serviceInfo.serviceName}'")
                onRegisteredName?.invoke(serviceInfo.serviceName)
                onSuccess()
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                // Error codes from NsdManager:
                //   FAILURE_ALREADY_ACTIVE (3) — already registered; treat as success
                //   FAILURE_MAX_LIMIT (4)      — too many services (should not happen)
                //   FAILURE_INTERNAL_ERROR (0) — system mDNS daemon issue
                if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE) {
                    Logger.w("mDNS $serviceLabel already active — treating as success")
                    onSuccess()
                } else {
                    Logger.e("mDNS registration FAILED for $serviceLabel, errorCode=$errorCode")
                    onFailure()
                }
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                Logger.d("mDNS unregistered: $serviceLabel")
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                // Non-fatal: the service will expire via mDNS TTL (~4500ms by default)
                Logger.w("mDNS unregistration failed for $serviceLabel, errorCode=$errorCode (non-fatal)")
            }
        }
    }

    companion object {
        /** Standard mDNS service type for AirPlay receivers. */
        private const val SERVICE_TYPE_AIRPLAY = "_airplay._tcp"

        /** Standard mDNS service type for RAOP (audio). Required alongside AirPlay. */
        private const val SERVICE_TYPE_RAOP = "_raop._tcp"

        /** AirPlay RTSP port — [RtspHandler] must listen on this port. */
        const val AIRPLAY_PORT = 7000

        /** Total `_airplay._tcp` registration attempts (first one plus numbered retries). */
        const val MAX_REGISTRATION_ATTEMPTS = 3
        // Feature bitmask / model / server version now live in AirPlayMdnsSpec (T-14).
    }
}
