package com.phairplay.ui

import android.os.Bundle
import com.phairplay.service.ServiceController
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.phairplay.BuildConfig
import com.phairplay.R
import com.phairplay.settings.AppSettings
import com.phairplay.settings.SettingsRepository
import com.phairplay.util.DiagnosticsAuth
import com.phairplay.util.Logger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * SettingsFragment — Settings screen for PhairPlay.
 *
 * WHY: Centralizes all user-configurable options in one screen. By separating
 * settings into their own Fragment, we keep MainActivity lean and make it easy
 * to navigate to/from settings via the nav panel.
 *
 * HOW: Reads current settings from [SettingsRepository] and populates the UI.
 * Each toggle/row saves immediately when changed (no "Save" button needed).
 * Settings changes take effect on the next service restart.
 *
 * Navigation: accessed via the "Settings" item in MainActivity's nav panel.
 */
class SettingsFragment : Fragment() {

    private lateinit var settingsRepository: SettingsRepository

    // Section header TextViews — set via include layout tag IDs
    private lateinit var headerDisplay: TextView
    private lateinit var headerProtocols: TextView
    private lateinit var headerAirPlay: TextView
    private lateinit var headerService: TextView
    private lateinit var headerDeveloper: TextView
    private lateinit var headerAbout: TextView

    // Settings rows
    private lateinit var rowDisplayName: LinearLayout
    private lateinit var textDisplayNameValue: TextView
    private lateinit var rowAirPlay: View
    private lateinit var rowMiracast: View
    private lateinit var rowCast: View
    private lateinit var rowDlna: View
    private lateinit var rowMirrorAudio: View
    private lateinit var rowPinAuth: View
    private lateinit var rowStartOnBoot: View
    private lateinit var rowDebugOverlay: View
    private lateinit var rowDiagnostics: View
    private lateinit var rowDebugInfo: View
    private lateinit var rowForceHighRes: View
    private lateinit var textVersionValue: TextView
    private lateinit var rowReset: LinearLayout

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_settings, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        settingsRepository = SettingsRepository(requireContext())
        bindViews(view)
        setSectionTitles()
        setRowLabels()
        loadAndPopulate()
    }

    // ─── View Binding ────────────────────────────────────────────────────────

    private fun bindViews(view: View) {
        // Each header is an <include> of settings_section_header.xml (a bare
        // TextView). The include's android:id IS the TextView's id, so look it up
        // directly — no nested lookup.
        headerDisplay   = view.findViewById(R.id.header_display)
        headerProtocols = view.findViewById(R.id.header_protocols)
        headerAirPlay   = view.findViewById(R.id.header_airplay)
        headerService   = view.findViewById(R.id.header_service)
        headerDeveloper = view.findViewById(R.id.header_developer)
        headerAbout     = view.findViewById(R.id.header_about)

        rowDisplayName      = view.findViewById(R.id.row_display_name)
        textDisplayNameValue = view.findViewById(R.id.text_display_name_value)
        rowAirPlay          = view.findViewById(R.id.row_airplay)
        rowMiracast         = view.findViewById(R.id.row_miracast)
        rowCast             = view.findViewById(R.id.row_cast)
        rowDlna             = view.findViewById(R.id.row_dlna)
        rowMirrorAudio      = view.findViewById(R.id.row_mirror_audio)
        rowPinAuth          = view.findViewById(R.id.row_pin_auth)
        rowStartOnBoot      = view.findViewById(R.id.row_start_on_boot)
        rowDebugOverlay     = view.findViewById(R.id.row_debug_overlay)
        rowDiagnostics      = view.findViewById(R.id.row_diagnostics)
        rowDebugInfo        = view.findViewById(R.id.row_debug_info)
        rowForceHighRes     = view.findViewById(R.id.row_force_high_res)
        textVersionValue    = view.findViewById(R.id.text_version_value)
        rowReset            = view.findViewById(R.id.row_reset)
    }

    /** Sets all section header titles from string resources. */
    private fun setSectionTitles() {
        headerDisplay.setText(R.string.settings_section_display)
        headerProtocols.setText(R.string.settings_section_protocols)
        headerAirPlay.setText(R.string.settings_section_airplay)
        headerService.setText(R.string.settings_section_service)
        headerDeveloper.setText(R.string.settings_section_developer)
        headerAbout.setText(R.string.settings_section_about)
    }

    /** Sets all row labels and subtitles from string resources. */
    private fun setRowLabels() {
        configureToggleRow(rowAirPlay,      R.string.setting_airplay_enabled,    R.string.setting_airplay_subtitle)
        configureToggleRow(rowMiracast,     R.string.setting_miracast_enabled,   R.string.setting_miracast_subtitle)
        configureToggleRow(rowCast,         R.string.setting_cast_enabled,       R.string.setting_cast_subtitle)
        configureToggleRow(rowDlna,         R.string.setting_dlna_enabled,       R.string.setting_dlna_subtitle)
        configureToggleRow(rowMirrorAudio,  R.string.setting_mirror_audio,       R.string.setting_mirror_audio_subtitle)
        configureToggleRow(rowPinAuth,      R.string.setting_pin_auth,           R.string.setting_pin_auth_subtitle)
        configureToggleRow(rowStartOnBoot,  R.string.setting_start_on_boot,      R.string.setting_start_on_boot_subtitle)
        configureToggleRow(rowDebugOverlay, R.string.setting_debug_overlay,      R.string.setting_debug_overlay_subtitle)
        configureToggleRow(rowDiagnostics,  R.string.setting_diagnostics,       R.string.setting_diagnostics_subtitle)
        configureToggleRow(rowForceHighRes, R.string.setting_force_high_res,      R.string.setting_force_high_res_subtitle)

        textVersionValue.text = BuildConfig.VERSION_NAME
    }

    /**
     * Sets the label and optional subtitle on a toggle row view.
     *
     * @param row       The row view (from settings_toggle_row.xml)
     * @param labelRes  String resource for the main label
     * @param subtitleRes String resource for the subtitle, or 0 to hide it
     */
    private fun configureToggleRow(row: View, labelRes: Int, subtitleRes: Int) {
        row.findViewById<TextView>(R.id.text_setting_label)?.setText(labelRes)
        val subtitle = row.findViewById<TextView>(R.id.text_setting_subtitle)
        if (subtitleRes != 0) {
            subtitle?.setText(subtitleRes)
            subtitle?.visibility = View.VISIBLE
        } else {
            subtitle?.visibility = View.GONE
        }
    }

    // ─── Settings Load & Save ────────────────────────────────────────────────

    /**
     * Loads the current settings and populates the UI.
     * Then sets up click/toggle listeners for each row.
     */
    private fun loadAndPopulate() {
        viewLifecycleOwner.lifecycleScope.launch {
            val settings = settingsRepository.settingsFlow.first()
            populateUI(settings)
            setupListeners()
        }
    }

    /** Populates all UI elements with values from [settings]. */
    private fun populateUI(settings: AppSettings) {
        textDisplayNameValue.text = settings.effectiveDisplayName.ifEmpty {
            getString(R.string.setting_display_name_system_default)
        }
        setToggle(rowAirPlay,      settings.airPlayEnabled)
        setToggle(rowMiracast,     settings.miracastEnabled)
        setToggle(rowCast,         settings.castEnabled)
        setToggle(rowDlna,         settings.dlnaEnabled)
        setToggle(rowMirrorAudio,  settings.mirrorAudioEnabled)
        setToggle(rowPinAuth,      settings.airPlayPinAuthEnabled)
        setToggle(rowStartOnBoot,  settings.startOnBoot)
        setToggle(rowDebugOverlay, settings.showDebugOverlay)
        setToggle(rowDiagnostics,  settings.diagnosticsEnabled)
        setToggle(rowForceHighRes, settings.forceHighResolution)
    }

    private fun setToggle(row: View, value: Boolean) {
        row.findViewById<SwitchCompat>(R.id.switch_setting)?.isChecked = value
    }

    /**
     * Sets up click and toggle listeners for all settings rows.
     * Each listener immediately persists the change via [SettingsRepository.update].
     *
     * No "Save" button is needed — settings are saved on every interaction. Rows whose value is
     * only read when a receiver starts go through [saveAndRestart]; the four protocol rows must do
     * the same, otherwise flipping "Miracast" writes a preference that nothing applies until the
     * user happens to restart the app (measured on the p230: 8 s after switching Miracast on there
     * was still no p2p interface and no RTSP listener, while the switch showed ON).
     */
    private fun setupListeners() {
        rowDisplayName.setOnClickListener { showDisplayNameDialog() }

        setToggleListener(rowAirPlay)      { enabled -> saveAndRestart { it.copy(airPlayEnabled = enabled) } }
        setToggleListener(rowMiracast)     { enabled -> saveAndRestart { it.copy(miracastEnabled = enabled) } }
        setToggleListener(rowCast)         { enabled -> saveAndRestart { it.copy(castEnabled = enabled) } }
        setToggleListener(rowDlna)         { enabled -> saveAndRestart { it.copy(dlnaEnabled = enabled) } }
        setToggleListener(rowMirrorAudio)  { enabled -> saveAndRestart { it.copy(mirrorAudioEnabled = enabled) } }
        setToggleListener(rowPinAuth)      { enabled -> saveAndRestart { it.copy(airPlayPinAuthEnabled = enabled) } }
        setToggleListener(rowStartOnBoot)  { enabled -> save { it.copy(startOnBoot = enabled) } }
        setToggleListener(rowDebugOverlay) { enabled -> save { it.copy(showDebugOverlay = enabled) } }
        // Turning diagnostics on mints the access token once; the service start
        // path reads it back and binds 8099 with it (DiagnosticsGate).
        setToggleListener(rowDiagnostics)  { enabled ->
            saveAndRestart {
                it.copy(
                    diagnosticsEnabled = enabled,
                    diagnosticsToken = if (enabled && !DiagnosticsAuth.isUsableToken(it.diagnosticsToken)) {
                        DiagnosticsAuth.generate()
                    } else {
                        it.diagnosticsToken
                    }
                )
            }
        }
        setToggleListener(rowForceHighRes) { enabled -> save { it.copy(forceHighResolution = enabled) } }

        rowReset.setOnClickListener { resetSettings() }
        rowDebugInfo.setOnClickListener { showDebugInfoDialog() }
    }

    private fun setToggleListener(row: View, onChanged: (Boolean) -> Unit) {
        // The whole row is clickable (better TV UX than just the Switch widget)
        row.setOnClickListener {
            val switch = row.findViewById<SwitchCompat>(R.id.switch_setting) ?: return@setOnClickListener
            val newValue = !switch.isChecked
            switch.isChecked = newValue
            onChanged(newValue)
        }
    }

    /**
     * Saves an updated [AppSettings] via the repository.
     * Runs in a coroutine so it doesn't block the UI thread.
     *
     * @param transform A function that takes the current settings and returns updated settings.
     */
    private fun save(transform: (AppSettings) -> AppSettings) {
        viewLifecycleOwner.lifecycleScope.launch {
            settingsRepository.update(transform)
            Logger.d("Settings saved")
        }
    }

    /**
     * Saves a setting that the AirPlay receiver only reads at startup (mirror-audio, PIN auth), then
     * restarts the service so the change applies immediately instead of on the next manual restart.
     */
    private fun saveAndRestart(transform: (AppSettings) -> AppSettings) {
        viewLifecycleOwner.lifecycleScope.launch {
            settingsRepository.update(transform)
            ServiceController.restart(requireContext())
            Logger.i("Settings saved — restarting receivers to apply")
        }
    }

    /**
     * Shows a dialog allowing the user to edit the AirPlay display name.
     *
     * WHY: The display name is what appears in the macOS/iOS AirPlay picker.
     * Changing it is infrequent but important for multi-TV households.
     *
     * TV UX notes:
     * - The EditText is pre-filled with the current name (empty = system default)
     * - Max length is enforced to [AppSettings.DISPLAY_NAME_MAX_LENGTH] (63 chars, mDNS limit)
     * - "OK" saves the new name; "Reset to default" clears to "" (system name); "Cancel" = no-op
     * - Name trimming is applied on save — pure-whitespace names are treated as blank
     *
     * Collision detection: Android's NsdManager automatically appends " (2)", " (3)" etc. if
     * another device on the network already uses the same mDNS name. This is transparent to
     * the user at save-time; the actual registered name is logged at registration.
     *
     * Uses the hand-drawn [TvDialogs.input] — the leanback AlertDialog's title
     * and buttons were invisible on the N1 (same bug as the player menus).
     */
    private fun showDisplayNameDialog() {
        // Read directly from the displayed value (already loaded)
        val displayed = textDisplayNameValue.text?.toString() ?: ""
        val currentName = if (displayed == getString(R.string.setting_display_name_system_default)) "" else displayed

        TvDialogs.input(
            context = requireContext(),
            title = getString(R.string.setting_display_name),
            prefill = currentName,
            hint = getString(R.string.setting_display_name_dialog_hint),
            maxLength = AppSettings.DISPLAY_NAME_MAX_LENGTH,
            onConfirm = { newName ->
                // Restart receivers so mDNS/SSDP and /info switch to the new name
                // right away instead of only after a manual Restart tap.
                saveAndRestart { it.copy(displayName = newName) }
                textDisplayNameValue.text = newName.ifEmpty {
                    getString(R.string.setting_display_name_system_default)
                }
                Logger.i("Display name updated to: '${newName.ifEmpty { "(system default)" }}'")
            },
            onReset = {
                saveAndRestart { it.copy(displayName = "") }
                textDisplayNameValue.text = getString(R.string.setting_display_name_system_default)
                Logger.i("Display name reset to system default")
            }
        )
    }

    /**
     * Ask for confirmation before wiping all settings. Cancel is the first row so
     * it takes initial D-pad focus on a TV remote — a single accidental OK press
     * must not reset the box.
     */
    private fun resetSettings() {
        TvDialogs.menu(
            requireContext(),
            getString(R.string.setting_reset_confirm_title),
            listOf(
                getString(R.string.setting_reset_confirm_cancel) to { },
                getString(R.string.setting_reset_confirm_ok) to { performReset() }
            )
        )
    }

    private fun performReset() {
        viewLifecycleOwner.lifecycleScope.launch {
            settingsRepository.resetToDefaults()
            val defaults = AppSettings.DEFAULT
            populateUI(defaults)
            // Restart so defaults take effect now — including closing the diagnostics
            // port (OP-01) that the toggle had opened.
            ServiceController.restart(requireContext())
            Logger.i("Settings reset to defaults")
        }
    }

    /** Shows the in-app DLNA/SSDP diagnostics dialog (debugging aid).
     *  Hand-drawn via [TvDialogs.info] — same reason as the display-name dialog. */
    private fun showDebugInfoDialog() {
        val context = requireContext()
        viewLifecycleOwner.lifecycleScope.launch {
            val settings = settingsRepository.settingsFlow.first()
            // The LAN address (and token, when the port is on) is what the user has
            // to retype on a laptop, so it is spelled out instead of left for them
            // to work out from the interface list below.
            val lanUrl = com.phairplay.util.NetworkUtils.getLocalIpv4()
                ?.let { "http://$it:${com.phairplay.util.DiagnosticsServer.PORT}/" }
                ?: "(未取得局域网地址)"
            val portOn = settings.diagnosticsEnabled && DiagnosticsAuth.isUsableToken(settings.diagnosticsToken)
            val copyUrl = if (portOn) "$lanUrl?token=${settings.diagnosticsToken}" else lanUrl
            val hint = if (portOn) {
                "诊断端口已开启：电脑浏览器打开 $copyUrl 可查看本机日志（/log 为跨重启全文，/tail 为实时）\n\n"
            } else {
                "诊断端口已关闭（设置 → 开发者 → 诊断端口 可开启；也可用 tools/collect-device-logs.sh 经 adb 抓取）\n\n"
            }
            TvDialogs.info(
                context = context,
                title = "调试信息",
                textProvider = { hint + com.phairplay.util.DebugLog.dump() },
                actions = listOf(
                    "复制" to {
                        val clipboard = context.getSystemService(
                            android.content.Context.CLIPBOARD_SERVICE
                        ) as android.content.ClipboardManager
                        // The URL goes too: "how do I get this off the box?" is the
                        // first question after reading a log on a TV screen.
                        clipboard.setPrimaryClip(
                            android.content.ClipData.newPlainText(
                                "PhairPlay debug", "$copyUrl\n\n${com.phairplay.util.DebugLog.dump()}"
                            )
                        )
                        android.widget.Toast.makeText(
                            context, "已复制到剪贴板", android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                )
            )
        }
    }
}
