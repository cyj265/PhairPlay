package com.phairplay.settings

/**
 * AppSettings — Immutable data model for all user-configurable PhairPlay settings.
 *
 * WHY: Centralizing all settings in one data class gives a single source of truth.
 * Any component that needs a setting reads from here. Any component that changes a
 * setting creates a new copy via [copy]. This makes settings changes explicit and
 * easy to test.
 *
 * HOW: Settings are persisted via [SettingsRepository]. Get the current settings
 * from [SettingsRepository.settingsFlow] and update them via [SettingsRepository.update].
 *
 * Example:
 *   // Read settings
 *   val settings = settingsRepository.settingsFlow.first()
 *   if (settings.airPlayEnabled) { ... }
 *
 *   // Change a setting
 *   settingsRepository.update { it.copy(displayName = "My TV") }
 */
data class AppSettings(

    // ─── Display ───────────────────────────────────────────────────────────
    /**
     * The name shown in sender pickers (AirPlay menu on Mac, Cast picker in Chrome, etc.).
     * If empty, the Android device name is used as a fallback.
     * Validated: max 63 characters, must not be blank after trimming.
     */
    val displayName: String = "",

    // ─── Protocols ─────────────────────────────────────────────────────────
    /**
     * Whether the AirPlay 2 receiver is enabled.
     * When false: mDNS advertisement is stopped, RTSP port 7000 is not opened.
     */
    val airPlayEnabled: Boolean = true,

    /**
     * Whether the Miracast (Wi-Fi Display) receiver is enabled.
     * When false: Wi-Fi P2P service advertisement is stopped.
     * Opt-in by default: enabling it brings up a Wi-Fi Direct group on the box's
     * wireless interface, which can disturb an existing Wi-Fi connection and is
     * ROM-dependent. Users who want PC/Android screen mirroring turn it on explicitly.
     */
    val miracastEnabled: Boolean = false,

    /**
     * Whether the Google Cast receiver is enabled.
     * This is the app's own Cast V2-over-TLS receiver (no Google Play Services needed).
     * When false: port 8009 is not opened and `_googlecast._tcp` is not advertised.
     * Opt-in by default because it adds a second discovery/port surface that can
     * collide with a built-in Chromecast receiver on some Google TV devices.
     */
    val castEnabled: Boolean = false,

    /**
     * Whether the DLNA/UPnP MediaRenderer receiver is enabled.
     * When true: the device advertises as a DLNA renderer via SSDP so phone
     * video apps (Bilibili, Tencent Video, iQiyi, YouTube…) can cast to it.
     * When false: SSDP advertisement and the UPnP HTTP control point are stopped.
     */
    val dlnaEnabled: Boolean = true,

    // ─── AirPlay specific ──────────────────────────────────────────────────
    /**
     * Whether AirPlay connections require PIN authentication.
     * When true: the user must confirm a 4-digit PIN shown on screen.
     * When false (default): any nearby Mac can connect without confirmation.
     */
    val airPlayPinAuthEnabled: Boolean = false,

    // ─── Service behavior ──────────────────────────────────────────────────
    /**
     * Whether PhairPlayService starts automatically on device boot.
     * Requires the RECEIVE_BOOT_COMPLETED permission to be effective.
     *
     * Defaults to TRUE on purpose: PhairPlay is a receiver — the moment the user
     * installs the APK on the TV box and backs out, the service must already be
     * advertising over mDNS/SSDP. With the old `false` default the box stayed
     * silent until the app was launched again (or a reboot happened), which to
     * the phone user looks exactly like "the TV cannot be found in the cast menu".
     */
    val startOnBoot: Boolean = true,

    // ─── Developer / Debug ─────────────────────────────────────────────────
    /**
     * Overlays a debug HUD on the streaming screen showing:
     * - Current frames per second
     * - Estimated A/V latency (ms)
     * - Active protocol name
     * Only useful for development and testing.
     */
    val showDebugOverlay: Boolean = false,

    /**
     * Whether the LAN diagnostics HTTP server (`8099`) is served.
     * OFF by default (OP-01): while off nothing binds the port, so a peer on the
     * LAN cannot observe casting activity. While on, requests need the random
     * [diagnosticsToken] (or come from loopback via `adb forward`).
     */
    val diagnosticsEnabled: Boolean = false,

    /**
     * Random per-install token for the diagnostics port (32 hex chars). Minted
     * when the switch is first turned on; blank while the feature has never been
     * enabled, and cleared by "reset to defaults".
     */
    val diagnosticsToken: String = "",

    // ─── Video ─────────────────────────────────────────────────────────────
    /**
     * When true, advertise a higher mirroring resolution (1440p) in the AirPlay `/info`
     * `displays` record so macOS renders/encodes the mirror at 2560×1440 instead of 1920×1080.
     * The TV surface is 1080p, so frames are downscaled (sharper text via supersampling) at
     * the cost of more decode work — heavier on low-end SoCs.
     */
    val forceHighResolution: Boolean = false,

    /**
     * When true, accept the mirroring audio stream (type 96, AAC-ELD), so the TV plays the
     * Mac's sound while mirroring. Enabled by default because video mirroring is expected to
     * carry sound; if a sender tears the mirror session down with audio on (realtime audio
     * clock-sync is not fully implemented), turn this switch off to keep video-only mirroring.
     */
    val mirrorAudioEnabled: Boolean = true
) {

    /** Advertised mirroring display size: 2560×1440 when [forceHighResolution], else 1920×1080. */
    val mirrorWidth: Int get() = if (forceHighResolution) 2560 else 1920
    val mirrorHeight: Int get() = if (forceHighResolution) 1440 else 1080

    /**
     * Returns the validated, trimmed display name.
     * If the stored name is blank, returns an empty string so callers
     * can fall back to the system device name.
     */
    val effectiveDisplayName: String
        get() = displayName.trim()

    /**
     * Returns true if at least one protocol is enabled.
     * If all are disabled, the service has nothing to do.
     */
    val anyProtocolEnabled: Boolean
        get() = airPlayEnabled || miracastEnabled || castEnabled || dlnaEnabled

    companion object {
        /** The default settings instance used on first launch. */
        val DEFAULT = AppSettings()

        /** Maximum allowed length for the display name (mDNS limit). */
        const val DISPLAY_NAME_MAX_LENGTH = 63
    }
}
