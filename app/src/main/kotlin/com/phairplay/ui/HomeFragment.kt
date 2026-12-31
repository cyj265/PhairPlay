package com.phairplay.ui

import androidx.core.content.ContextCompat
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color
import android.os.Bundle
import android.os.IBinder
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.phairplay.R
import com.phairplay.dlna.DlnaReceiver
import com.phairplay.service.PhairPlayService
import com.phairplay.service.Protocol
import com.phairplay.service.ProtocolState
import com.phairplay.service.ServiceController
import com.phairplay.service.ServiceState
import com.phairplay.settings.SettingsRepository
import com.phairplay.util.Logger
import com.phairplay.util.NetworkUtils
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * HomeFragment — The main screen of PhairPlay.
 *
 * WHY: Shows the status of all three receiver protocols (AirPlay / Miracast / Cast)
 * and provides Start / Stop / Restart controls. Designed for TV: large cards,
 * D-pad navigable, Google TV Streamer design language.
 *
 * HOW: Binds to [PhairPlayService] to receive real-time state updates.
 * User interactions call [ServiceController] to send commands to the service.
 *
 * Navigation: accessed via the "Home" item in MainActivity's nav panel.
 */
class HomeFragment : Fragment() {

    // Service binding — gives direct access to PhairPlayService StateFlows
    private var service: PhairPlayService? = null
    private var isBound = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = (binder as? PhairPlayService.LocalBinder)?.getService()
            isBound = true
            Logger.d("HomeFragment: bound to PhairPlayService")
            observeServiceState()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            isBound = false
            Logger.d("HomeFragment: unbound from PhairPlayService")
        }
    }

    // View references — bound in onViewCreated
    private lateinit var textPageTitle: TextView
    private lateinit var textDeviceName: TextView
    private lateinit var textServiceState: TextView
    private lateinit var dotServiceState: View
    private lateinit var cardAirPlay: View
    private lateinit var cardMiracast: View
    private lateinit var cardCast: View
    private lateinit var cardDlna: View

    /** Most recent DLNA startup error message, re-applied after card redraws. */
    private var lastDlnaError: String? = null

    /** Per-protocol session flags driving the page title (see [updateHomeTitle]). */
    private var airPlayConnected = false
    private var dlnaConnected = false
    /** Latest ProtocolState per card, kept so a service stop/start can re-render them. */
    private var airPlayState = ProtocolState.DISABLED
    private var miracastState = ProtocolState.DISABLED
    private var castState = ProtocolState.DISABLED
    private var dlnaState = ProtocolState.DISABLED
    /** True while the service itself is stopped (DISABLED then means "service off", not "switch off"). */
    private var serviceStopped = false
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnRestart: Button

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_home, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        bindViews(view)
        configureProtocolCards()
        configureButtons()
        settingsRepository = SettingsRepository(requireContext())
        observeDisplayName()
    }

    override fun onStart() {
        super.onStart()
        // Bind to the service so we can observe its StateFlows
        val intent = Intent(requireContext(), PhairPlayService::class.java)
        requireContext().bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    override fun onStop() {
        super.onStop()
        if (isBound) {
            requireContext().unbindService(serviceConnection)
            isBound = false
        }
    }

    // ─── View Setup ──────────────────────────────────────────────────────────

    private fun bindViews(view: View) {
        textPageTitle    = view.findViewById(R.id.text_page_title)
        textDeviceName   = view.findViewById(R.id.text_device_name)
        textServiceState = view.findViewById(R.id.text_service_state)
        dotServiceState  = view.findViewById(R.id.dot_service_state)
        cardAirPlay      = view.findViewById(R.id.card_airplay)
        cardMiracast     = view.findViewById(R.id.card_miracast)
        cardCast         = view.findViewById(R.id.card_cast)
        cardDlna         = view.findViewById(R.id.card_dlna)
        btnStart         = view.findViewById(R.id.btn_start)
        btnStop          = view.findViewById(R.id.btn_stop)
        btnRestart       = view.findViewById(R.id.btn_restart)
    }

    /**
     * Sets the static content on each protocol card: icon and protocol name.
     * The dynamic parts (state, detail text) are updated when service state changes.
     */
    private fun configureProtocolCards() {
        setupCard(cardAirPlay,  R.drawable.ic_airplay,  R.string.protocol_airplay)
        setupCard(cardMiracast, R.drawable.ic_miracast, R.string.protocol_miracast)
        setupCard(cardCast,     R.drawable.ic_cast,     R.string.protocol_cast)
        setupCard(cardDlna,     R.drawable.ic_dlna,     R.string.protocol_dlna)
    }

    private fun setupCard(card: View, iconRes: Int, nameRes: Int) {
        card.findViewById<android.widget.ImageView>(R.id.img_protocol_icon)?.setImageResource(iconRes)
        card.findViewById<TextView>(R.id.text_protocol_name)?.setText(nameRes)
        // Tapping the DLNA card returns to playback. Without this the only way
        // back after Back left the player was the nav pill, and users naturally
        // press the card that says DLNA.
        if (card == cardDlna) {
            card.isFocusable = true
            card.setOnClickListener {
                (activity as? com.phairplay.MainActivity)?.returnToDlnaPlayback()
            }
        }
    }

    /**
     * Configures Start / Stop / Restart button click listeners.
     * Calls [ServiceController] which sends Intent actions to [PhairPlayService].
     */
    private fun configureButtons() {
        btnStart.setOnClickListener {
            Logger.d("User tapped Start")
            ServiceController.start(requireContext())
        }
        btnStop.setOnClickListener {
            Logger.d("User tapped Stop")
            ServiceController.stop(requireContext())
        }
        btnRestart.setOnClickListener {
            Logger.d("User tapped Restart")
            ServiceController.restart(requireContext())
        }
    }

    /**
     * Shows the device's AirPlay/DLNA name on the HomeScreen so the user knows
     * what to look for in their sender's picker.
     *
     * Reads the same effective name the receivers advertise: the user-configured
     * display name when set, otherwise the Android device name. Reading only the
     * system name made the home screen keep showing the old name after a rename
     * even though mDNS/SSDP had switched to the new one.
     */
    private fun observeDisplayName() {
        viewLifecycleOwner.lifecycleScope.launch {
            settingsRepository.settingsFlow.collectLatest { settings ->
                showDeviceName(settings.effectiveDisplayName)
            }
        }
    }

    private fun showDeviceName(displayName: String = "") {
        val name = displayName.trim().ifEmpty { NetworkUtils.getDeviceName(requireContext()) }
        textDeviceName.text = getString(R.string.home_device_visible_as, name)
    }

    // ─── State Observation ───────────────────────────────────────────────────

    /**
     * Starts collecting state updates from [PhairPlayService].
     * Called after the service is bound. Each StateFlow is collected independently
     * so that a change in one protocol card doesn't trigger a full UI redraw.
     */
    private fun observeServiceState() {
        val svc = service ?: return

        viewLifecycleOwner.lifecycleScope.launch {
            svc.serviceState.collectLatest { state -> updateServiceStateBadge(state) }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            svc.airPlayState.collectLatest { state ->
                airPlayState = state
                airPlayConnected = state == ProtocolState.CONNECTED
                updateProtocolCard(cardAirPlay, state)
                updateHomeTitle()
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            svc.miracastState.collectLatest { state ->
                miracastState = state
                updateProtocolCard(cardMiracast, state)
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            svc.castState.collectLatest { state ->
                castState = state
                updateProtocolCard(cardCast, state)
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            svc.dlnaState.collectLatest { state ->
                dlnaState = state
                dlnaConnected = state == ProtocolState.CONNECTED
                updateProtocolCard(cardDlna, state)
                updateHomeTitle()
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            svc.dlnaError.collectLatest { error ->
                lastDlnaError = error
                if (!error.isNullOrBlank()) {
                    cardDlna.findViewById<TextView>(R.id.text_protocol_detail)?.text = error
                }
            }
        }
    }

    /**
     * Updates the global service state badge (top-right corner of HomeScreen).
     * Colors and text reflect whether the service is running, stopped, or restarting.
     */
    private fun updateServiceStateBadge(state: ServiceState) {
        val (textRes, colorRes) = when (state) {
            is ServiceState.Running    -> Pair(R.string.service_state_running,    R.color.status_running)
            is ServiceState.Stopped    -> Pair(R.string.service_state_stopped,    R.color.status_stopped)
            is ServiceState.Restarting -> Pair(R.string.service_state_restarting, R.color.status_transitioning)
            is ServiceState.Error      -> Pair(R.string.service_state_error,      R.color.status_stopped)
        }
        textServiceState.setText(textRes)
        dotServiceState.background.setTint(ContextCompat.getColor(requireContext(), colorRes))
        // A stopped service reports every protocol as DISABLED. Re-render the
        // cards so they say "service stopped" instead of wrongly telling the
        // user the protocol switch in Settings is off.
        val stopped = state is ServiceState.Stopped
        if (stopped != serviceStopped) {
            serviceStopped = stopped
            updateProtocolCard(cardAirPlay, airPlayState)
            updateProtocolCard(cardMiracast, miracastState)
            updateProtocolCard(cardCast, castState)
            updateProtocolCard(cardDlna, dlnaState)
        }
    }

    /**
     * Updates a single protocol status card with the current [ProtocolState].
     *
     * @param card      The card root view (cardAirPlay, cardMiracast, or cardCast).
     * @param state     The current state of this protocol.
     */
    private fun updateProtocolCard(card: View, state: ProtocolState) {
        val dot    = card.findViewById<View>(R.id.dot_protocol_status)
        val stateText = card.findViewById<TextView>(R.id.text_protocol_state)
        val detail = card.findViewById<TextView>(R.id.text_protocol_detail)

        val (stateRes, colorRes, detailRes) = when {
            state == ProtocolState.DISABLED && serviceStopped ->
                Triple(R.string.service_state_stopped, R.color.status_stopped, R.string.protocol_detail_service_stopped)
            state == ProtocolState.DISABLED ->
                Triple(R.string.protocol_state_disabled, R.color.status_disabled, R.string.protocol_detail_disabled)
            state == ProtocolState.ADVERTISING ->
                Triple(R.string.protocol_state_advertising, R.color.status_running, R.string.protocol_detail_waiting)
            state == ProtocolState.CONNECTED ->
                Triple(R.string.protocol_state_connected, R.color.status_running, R.string.home_protocol_detail_connected)
            else ->
                Triple(R.string.protocol_state_error, R.color.status_stopped, R.string.protocol_detail_error)
        }

        stateText.setText(stateRes)
        detail.setText(detailRes)
        dot.background.setTint(ContextCompat.getColor(requireContext(), colorRes))

        // A DLNA startup failure carries a concrete message; keep showing it
        // instead of the generic error hint (the dlnaState emission may arrive
        // after the dlnaError emission and would otherwise overwrite it).
        if (card === cardDlna && state == ProtocolState.ERROR && !lastDlnaError.isNullOrBlank()) {
            detail.text = lastDlnaError
        }

        // AirPlay-aligned: a connected card names what is on screen. For DLNA
        // that is the media title the sender embedded in DIDL-Lite — the same
        // way the AirPlay notification names its sender while streaming.
        if (card === cardDlna && state == ProtocolState.CONNECTED) {
            val media = com.phairplay.dlna.DlnaMediaMeta.title
            if (!media.isNullOrBlank()) {
                detail.text = getString(R.string.home_dlna_now_playing, media)
            }
        }
    }

    /**
     * The page title mirrors the session state, exactly like the AirPlay
     * receiver flow: idle → "已就绪，等待连接"; a live session → what is
     * casting (protocol + media title when known). The title used to be the
     * static XML string, so it claimed "waiting" even mid-playback.
     */
    private fun updateHomeTitle() {
        textPageTitle.text = when {
            dlnaConnected -> {
                val media = com.phairplay.dlna.DlnaMediaMeta.title
                if (media.isNullOrBlank()) getString(R.string.home_title_streaming, "DLNA")
                else getString(R.string.home_title_streaming_media, "DLNA", headerTitle(media))
            }
            airPlayConnected -> getString(R.string.home_title_streaming, "AirPlay")
            else -> getString(R.string.home_title)
        }
    }

    /**
     * Douyin and Toutiao put the whole post caption in DIDL's `dc:title`:
     * newlines, a disclaimer sentence and a run of #topics. The header is one
     * 32sp line, so the raw value wrapped to five lines and pushed every card
     * below the fold. Prefer the 《title》 the caption names, else the first
     * sentence, and never more than one short line.
     */
    private fun headerTitle(raw: String): String {
        val clean = raw.replace(Regex("#\\S*"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val base = Regex("《[^》]{1,20}》").find(clean)?.value
            ?: clean.substringBefore('。').substringBefore('…').trim()
        return if (base.length <= 20) base else base.take(20).trimEnd() + "…"
    }
}
