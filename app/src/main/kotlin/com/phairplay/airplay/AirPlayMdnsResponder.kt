package com.phairplay.airplay

import android.content.Context
import android.net.wifi.WifiManager
import com.phairplay.util.Logger
import com.phairplay.util.NetworkUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.BindException
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.Collections

/**
 * T-14: picks the LAN interfaces the supplementary mDNS responder should cover.
 *
 * WHY: [android.net.nsd.NsdManager] (mdnsd) answers only on the interface it considers the
 * device's network. With Ethernet and Wi-Fi both up, the other interface never answers
 * AirPlay queries. The responder therefore answers on every LAN-like IPv4 interface
 * whose address differs from the primary one NsdManager already covers.
 */
internal object MdnsInterfacePlan {
    private val LAN_PREFIXES = listOf("eth", "en", "wlan", "wifi")

    private fun isExcluded(name: String): Boolean =
        name.startsWith("p2p") || name.contains("softap") || name.startsWith("ap") ||
            name.contains("rmnet") || name.contains("ccmni") || name.contains("wwan") ||
            name.contains("tun") || name.contains("ppp") || name.contains("bluetooth") ||
            name.contains("usb") || name.contains("v4-radio") || name.contains("dummy") ||
            name.contains("sit") || name.contains("ip6tnl") || name.contains("wpan")

    /** True for Ethernet / Wi-Fi style LAN adapters (hotspot, P2P, cellular and tunnels excluded). */
    fun isLanLike(name: String): Boolean {
        val n = name.lowercase()
        if (isExcluded(n)) return false
        return LAN_PREFIXES.any { n.startsWith(it) }
    }

    /**
     * Returns the `(interfaceName, ipv4)` pairs to answer on: LAN-like, not [primaryIp]
     * (already served by NsdManager), one entry per distinct address.
     */
    fun select(primaryIp: String?, candidates: List<Pair<String, String>>): List<Pair<String, String>> =
        candidates.filter { (iface, ip) -> isLanLike(iface) && ip.isNotBlank() && ip != primaryIp }
            .distinctBy { it.second }
}

/**
 * T-14: supplementary mDNS responder for LAN interfaces that NsdManager does not advertise on.
 *
 * Does NOT replace NsdManager: [MdnsService] keeps its normal two registrations; this class only
 * adds a per-interface MulticastSocket responder (PTR/SRV/TXT/A for the actual registered
 * `_airplay._tcp` and `_raop._tcp` names) on the remaining interfaces, e.g. Wi-Fi when mdnsd
 * answers on Ethernet (or the other way round). Interfaces are re-scanned every
 * [scanIntervalMs] so a link that comes up later is covered.
 *
 * WHY QUERY-ONLY AND ALWAYS UNICAST:
 * NsdManager's mdnsd and this responder are two independent mDNS responders on one device. If
 * both sent unsolicited multicast announcements with the same instance name (and both interfaces
 * share an L2 segment, as Ethernet + Wi-Fi usually do on a home router), mdnsd would see the
 * other responder's announcement as a name conflict and rename its own service — which then
 * disagrees with the supplement. So this responder stays silent until a sender asks (PTR/SRV/
 * TXT/A query on 224.0.0.251:5353 or unicast to the interface IP) and answers only the querier
 * (always unicast). Senders discover through their normal mDNS browse query; mdnsd never sees a
 * competing announcement and keeps its own name.
 */
internal class AirPlayMdnsResponder(
    context: Context,
    airPlayName: String,
    raopName: String,
    private val scanIntervalMs: Long = 10_000L
) {
    private val appContext: Context = context.applicationContext ?: context
    private val lock = Any()
    private var scope: CoroutineScope? = null
    private val workers = mutableMapOf<String, Job>()
    private var lastSelected: Set<String>? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)

    @Volatile private var airPlayInstance: String = airPlayName
    @Volatile private var raopInstance: String = raopName
    @Volatile private var airPlayTxt: Map<String, String> = emptyMap()
    @Volatile private var raopTxt: Map<String, String> = emptyMap()

    /** Starts the reconcile loop. Idempotent; failures are logged and never block AirPlay itself. */
    fun start() {
        val active: CoroutineScope
        synchronized(lock) {
            if (scope != null) return
            active = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            scope = active
        }
        active.launch {
            var lockHeld: WifiManager.MulticastLock? = null
            try {
                airPlayTxt = AirPlayMdnsSpec.airPlayTxt(appContext)
                raopTxt = AirPlayMdnsSpec.raopTxt(appContext)
                lockHeld = (appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                    ?.createMulticastLock("phairplay-airplay-mdns")
                    ?.apply { setReferenceCounted(false); acquire() }
                while (isActive) {
                    reconcile(active)
                    withTimeoutOrNull(scanIntervalMs) { wake.receive() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w("T-14 mDNS 补充宣告异常: ${e.message}")
            } finally {
                runCatching { lockHeld?.let { if (it.isHeld) it.release() } }
            }
        }
    }

    /** Stops every interface worker. */
    fun stop() {
        val active: CoroutineScope?
        synchronized(lock) { active = scope; scope = null }
        active?.cancel()
    }

    /**
     * Adopts the instance names NsdManager actually registered (it appends " (2)" on a name
     * collision) so the extra interfaces advertise the same names as the primary one.
     * Restarts the workers only when a name really changed.
     */
    fun updateNames(airPlayName: String, raopName: String) {
        synchronized(lock) {
            if (airPlayName == airPlayInstance && raopName == raopInstance) return
            airPlayInstance = airPlayName
            raopInstance = raopName
            workers.values.forEach { it.cancel() }
            workers.clear()
        }
        wake.trySend(Unit)
    }

    // ─── Private: per-interface workers ──────────────────────────────────────

    private fun reconcile(parent: CoroutineScope) {
        val primary = runCatching { NetworkUtils.getLocalIpv4() }.getOrNull()
        val candidates = lanCandidates()
        val selected = MdnsInterfacePlan.select(primary, candidates)
        val wanted = selected.map { "${it.first}/${it.second}" }.toSet()
        if (wanted != lastSelected) {
            lastSelected = wanted
            Logger.i("T-14 mDNS 接口选择: primary=$primary candidates=$candidates selected=$selected")
        }
        val stale = synchronized(lock) {
            val removed = workers.filterKeys { it !in wanted }
            removed.keys.forEach { workers.remove(it) }
            removed.values.toList()
        }
        stale.forEach { it.cancel() }
        for ((iface, ip) in selected) {
            val key = "$iface/$ip"
            val running = synchronized(lock) { workers[key]?.isActive == true }
            if (!running) launchWorker(parent, key, ip)
        }
    }

    private fun lanCandidates(): List<Pair<String, String>> = try {
        val out = mutableListOf<Pair<String, String>>()
        val ifaces = NetworkInterface.getNetworkInterfaces()
        if (ifaces != null) {
            for (ni in Collections.list(ifaces)) {
                // NOTE: no ni.isUp gate — Android reports an associated Wi-Fi interface as
                // "up=false" while it still carries a routable IPv4 address (p230 first-gen
                // bcmdhd driver, state DORMANT). The name blacklist and IPv4 presence decide.
                if (ni.isLoopback) continue
                for (addr in ni.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        addr.hostAddress?.let { out += ni.name to it }
                    }
                }
            }
        }
        out
    } catch (e: Exception) {
        Logger.w("T-14 mDNS 枚举网卡失败: ${e.message}")
        emptyList()
    }

    private fun launchWorker(parent: CoroutineScope, key: String, ip: String) {
        val job = parent.launch {
            val group = InetSocketAddress("224.0.0.251", 5353)
            val multicast = try {
                MulticastSocket(null)
            } catch (e: Exception) {
                Logger.w("T-14 mDNS [$ip] 无法创建 socket: ${e.message}")
                return@launch
            }
            try {
                val ni = NetworkInterface.getByInetAddress(InetAddress.getByName(ip))
                if (ni == null) {
                    Logger.w("T-14 mDNS [$ip] 找不到对应网卡，跳过")
                    return@launch
                }
                val packet = AirPlayMdnsPacket(ip, airPlayInstance, raopInstance, airPlayTxt, raopTxt)
                multicast.reuseAddress = true
                // Prefer binding the interface address so unicast queries to ip:5353 reach this
                // socket; fall back to the wildcard port when the bind is refused.
                try {
                    multicast.bind(InetSocketAddress(ip, 5353))
                } catch (_: BindException) {
                    multicast.bind(InetSocketAddress(5353))
                } catch (_: SocketException) {
                    multicast.bind(InetSocketAddress(5353))
                }
                multicast.networkInterface = ni
                multicast.timeToLive = 255
                multicast.soTimeout = 1_000
                multicast.joinGroup(group, ni)
                Logger.i("T-14 mDNS 补充应答 on $ip (${ni.name})")
                val buffer = ByteArray(9000)
                while (isActive) {
                    val request = DatagramPacket(buffer, buffer.size)
                    try {
                        multicast.receive(request)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    val query = packet.query(buffer.copyOf(request.length), request.port) ?: continue
                    val response = packet.response(query = query)
                    // Always answer the querier only — see the class comment (no multicast answers
                    // or announcements that mdnsd on a shared L2 could read as a name conflict).
                    multicast.send(DatagramPacket(response, response.size, request.socketAddress))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive) Logger.w("T-14 mDNS [$ip] 补充应答失败: ${e.message}")
            } finally {
                withContext(NonCancellable) { runCatching { multicast.close() } }
            }
        }
        synchronized(lock) {
            workers[key] = job
            job.invokeOnCompletion { synchronized(lock) { if (workers[key] === job) workers.remove(key) } }
        }
    }
}
