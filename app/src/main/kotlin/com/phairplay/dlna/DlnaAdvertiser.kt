package com.phairplay.dlna

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import com.phairplay.dlna.transport.AndroidStreamServer
import com.phairplay.dlna.transport.ManualDlnaHttp
import com.phairplay.dlna.transport.ManualSsdp
import com.phairplay.util.DebugLog
import com.phairplay.util.Logger
import com.phairplay.util.NetworkUtils
import java.net.InetAddress

/**
 * DlnaAdvertiser — owns the DLNA description server and the SSDP advertisement (T-15).
 *
 * WHY: (1) SSDP used to be started before the HTTP description server was bound, so an
 * M-SEARCH answered in that window carried a LOCATION nothing served yet. (2) The network
 * callback was one-shot and only used when the box had no IP at start, so after a network
 * drop the renderer was never re-announced (upstream `1384548` / `6c35b6f`).
 *
 * HOW: [start] brings the HTTP server up first, then announces on the current LAN IPv4 — or
 * waits for the address. A permanent network callback stops the advertisement on loss and
 * runs [DlnaReadvertisePlan] on recovery / address change.
 *
 * All methods are main-thread only (the receiver calls them from the main thread and the
 * network callback results are posted onto [mainHandler]).
 */
internal class DlnaAdvertiser(
    private val context: Context,
    private val mainHandler: Handler,
    private val newServer: () -> AndroidStreamServer = { AndroidStreamServer(ManualDlnaHttp.CONTROL_PORT) },
    private val newSsdp: () -> ManualSsdp = { ManualSsdp() },
    private val currentIp: () -> String? = { NetworkUtils.getLocalIpv4() },
    private val networkRequest: () -> NetworkRequest = { buildNetworkRequest() },
) {
    private var httpServer: AndroidStreamServer? = null
    private var manualSsdp: ManualSsdp? = null
    /** IPv4 the current SSDP instance was started with; null while not advertising. */
    private var advertisedIp: String? = null
    /** Port the description server really bound (preferred port unless it was taken). */
    var port: Int = ManualDlnaHttp.CONTROL_PORT
        private set
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /** True while the description server is bound and its accept loop is running. */
    val isServing: Boolean get() = httpServer?.isServing == true

    /**
     * Binds the description server, then advertises it (or waits for an address).
     *
     * @return the port the description server really bound.
     * @throws java.io.IOException when even the fallback ports cannot be bound — the caller
     *   reports the DLNA startup error as before.
     */
    fun start(): Int {
        startHttpServer()
        watchNetwork()
        onNetworkChanged("启动")
        return port
    }

    /** Stops the advertisement, the network callback and the description server. */
    fun stop() {
        unregisterNetwork()
        stopSsdp()
        advertisedIp = null
        try {
            httpServer?.stop()
        } catch (t: Throwable) {
            Logger.w("DLNA HTTP server stop warning: ${t.message}")
        }
        httpServer = null
    }

    private fun startHttpServer() {
        val server = newServer()
        server.start(InetAddress.getByName("0.0.0.0"))
        httpServer = server
        val actual = server.port
        if (actual != port) {
            val previous = port
            port = actual
            if (previous == ManualDlnaHttp.CONTROL_PORT) {
                DebugLog.log("DLNA", "${ManualDlnaHttp.CONTROL_PORT} 已被占用 → 控制服务改用 $actual")
            }
        }
    }

    private fun watchNetwork() {
        if (networkCallback != null) return
        try {
            val cm = context.applicationContext
                .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    mainHandler.post { onNetworkChanged("网络可用") }
                }

                override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                    mainHandler.post { onNetworkChanged("地址更新") }
                }

                override fun onLost(network: Network) {
                    mainHandler.post { onNetworkLost() }
                }
            }
            networkCallback = callback
            cm.registerNetworkCallback(networkRequest(), callback)
            DebugLog.log("SSDP", "已监听局域网IP下发")
        } catch (e: Exception) {
            Logger.w("等待局域网IP失败: ${e.message}")
            DebugLog.ssdpStatus = "未启动: 未获取到局域网IP"
        }
    }

    private companion object {
        fun buildNetworkRequest(): NetworkRequest =
            NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .build()
    }

    private fun unregisterNetwork() {
        networkCallback?.let { cb ->
            try {
                (context.applicationContext
                    .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)
                    .unregisterNetworkCallback(cb)
            } catch (ignored: Exception) {
            }
        }
        networkCallback = null
    }

    /** Main thread: decide from the current state what has to happen. */
    private fun onNetworkChanged(reason: String) {
        val ip = currentIp()
        when (DlnaReadvertisePlan.decide(ip, advertisedIp, isServing)) {
            DlnaReadvertisePlan.Action.WAIT_FOR_NETWORK -> {
                DebugLog.ssdpStatus = "等待局域网IP下发…"
                Logger.w("Manual SSDP skipped: no LAN IPv4 found — waiting for the box to get an address")
            }
            DlnaReadvertisePlan.Action.NONE -> {}
            DlnaReadvertisePlan.Action.REBROADCAST -> startSsdp(ip ?: return, reason)
            DlnaReadvertisePlan.Action.REBUILD_SERVER_AND_REBROADCAST -> {
                try {
                    httpServer?.stop()
                    httpServer = null
                    startHttpServer()
                } catch (t: Throwable) {
                    Logger.e("DLNA HTTP server rebuild failed", t)
                    DebugLog.ssdpStatus = "未启动: ${t.message}"
                    return
                }
                startSsdp(ip ?: return, reason)
            }
        }
    }

    /** Main thread: the network went away. Stop announcing until it comes back. */
    private fun onNetworkLost() {
        stopSsdp()
        advertisedIp = null
        DebugLog.ssdpStatus = "网络断开，等待恢复后重新广播"
        DebugLog.log("SSDP", "网络断开：停止 SSDP，等待恢复后重新宣告")
    }

    private fun stopSsdp() {
        try {
            manualSsdp?.stop()
        } catch (t: Throwable) {
            Logger.w("Manual SSDP stop warning: ${t.message}")
        }
        manualSsdp = null
    }

    private fun startSsdp(ip: String, reason: String) {
        try {
            stopSsdp()
            manualSsdp = newSsdp().apply { start(ip, port) }
            advertisedIp = ip
            DebugLog.ssdpStatus = "运行中 (端口 1900)"
            DebugLog.log("SSDP", "SSDP 宣告（$reason） on $ip:1900 port=$port")
            Logger.i("Manual SSDP started on $ip:1900（$reason）")
        } catch (t: Throwable) {
            Logger.i("Manual SSDP start failed: ${t.message}")
            DebugLog.ssdpStatus = "未启动: ${t.message}"
        }
    }
}
