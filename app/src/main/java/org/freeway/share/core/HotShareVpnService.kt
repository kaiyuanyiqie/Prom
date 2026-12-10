package org.freeway.share.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import android.util.Log
import androidx.core.app.NotificationCompat
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborEntryIterator
import io.nekohasekai.libbox.NeighborUpdateListener
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.RoutePrefixIterator
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import org.freeway.share.R
import org.freeway.share.data.NodeStore
import org.freeway.share.ui.MainActivity
import java.io.File
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InterfaceAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.net.NetworkInterface as JavaNetworkInterface
import io.nekohasekai.libbox.NetworkInterface as BoxNetworkInterface

/**
 * The VPN service: owns the system TUN interface and the sing-box core
 * (through libbox's command server). Also implements the platform bridge
 * the core needs (open the TUN, protect sockets, report interfaces).
 */
class HotShareVpnService : VpnService(), PlatformInterface, CommandServerHandler {

    companion object {
        private const val TAG = "HotShareVpnService"
        private const val ACTION_START = "org.freeway.share.action.START"
        private const val ACTION_STOP = "org.freeway.share.action.STOP"
        private const val ACTION_REBUILD = "org.freeway.share.action.REBUILD"
        private const val CHANNEL_ID = "hotshare_vpn"
        private const val NOTIFICATION_ID = 1001

        fun start(context: Context) {
            context.startService(Intent(context, HotShareVpnService::class.java).setAction(ACTION_START))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, HotShareVpnService::class.java).setAction(ACTION_STOP))
        }

        /** Restart the core with the current node + share settings. */
        fun rebuild(context: Context) {
            context.startService(Intent(context, HotShareVpnService::class.java).setAction(ACTION_REBUILD))
        }
    }

    private var commandServer: CommandServer? = null
    private var tunInterface: ParcelFileDescriptor? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var interfaceListener: InterfaceUpdateListener? = null
    private val setupDone = AtomicBoolean(false)
    private val dnsTransport: LocalDnsTransport? by lazy {
        getSystemService(ConnectivityManager::class.java)?.let { LocalDnsTransport(it) }
    }

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ConnectTrace.mark(this, "service-action:${intent?.action ?: "start"}")
        when (intent?.action) {
            ACTION_STOP -> stopCore()
            ACTION_REBUILD -> reloadCore()
            else -> startCore()
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // The user swiped the app out of the recents list. That is
        // NOT a disconnect request: this service is a started
        // foreground service returning START_STICKY, so the tunnel
        // (and the share entry it carries) stays up. Only the
        // notification's 断开 action, the in-app disconnect button
        // or a system VPN revoke (onRevoke) tears it down.
        ConnectTrace.mark(this, "task-removed-keep")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        closeTun()
        try {
            commandServer?.closeService()
        } catch (e: Exception) {
            // already closed
        }
        try {
            commandServer?.close()
        } catch (e: Exception) {
            // already closed
        }
        commandServer = null
        super.onDestroy()
    }

    override fun onRevoke() {
        stopCore()
        super.onRevoke()
    }

    private fun startCore() {
        if (CoreState.phase == CoreState.Phase.ON || CoreState.phase == CoreState.Phase.STARTING) return
        CoreState.phase = CoreState.Phase.STARTING
        CoreState.lastError = null
        ConnectTrace.mark(this, "connect-begin")
        startForegroundNotification()
        ConnectTrace.mark(this, "fg-notification-posted")
        Thread {
            try {
                ensureLibboxSetup()
                ConnectTrace.mark(this, "libbox-setup-done")
                val server = commandServer ?: Libbox.newCommandServer(this, this).also {
                    commandServer = it
                    it.start()
                }
                ConnectTrace.mark(this, "command-server-ready")
                val joinTarget = JoinManager.target
                val config = if (joinTarget != null) {
                    // Join mode: the only way out is the friend's share
                    // entry (HTTP proxy). The node-based path below is
                    // untouched and still the default.
                    ConnectTrace.mark(this, "config-built:join-http")
                    ConfigBuilder.buildJoinConfig(joinTarget.host, joinTarget.port)
                } else {
                    val node = NodeStore.selectedNode(this)
                        ?: throw IllegalStateException("no node selected")
                    ConnectTrace.mark(this, "config-built:${node.protocol}")
                    ConfigBuilder.buildConfig(node, ShareManager.settings())
                }
                Libbox.checkConfig(config)
                ConnectTrace.mark(this, "check-config-ok")
                ConnectTrace.mark(this, "start-or-reload-begin")
                server.startOrReloadService(config, OverrideOptions())
                ConnectTrace.mark(this, "start-or-reload-returned")
                CoreState.phase = CoreState.Phase.ON
                ConnectTrace.mark(this, "core-on")
                updateNotification()
                SelfCheck.runAsync(this)
            } catch (e: Exception) {
                Log.e(TAG, "start failed", e)
                ConnectTrace.mark(this, "failed:${e.javaClass.simpleName}:${e.message?.take(160)}")
                CoreState.lastError = getString(R.string.connect_failed)
                CoreState.phase = CoreState.Phase.OFF
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }.start()
    }

    private fun reloadCore() {
        val server = commandServer ?: return
        if (CoreState.phase != CoreState.Phase.ON) return
        Thread {
            try {
                ConnectTrace.mark(this, "reload-begin")
                val joinTarget = JoinManager.target
                val config = if (joinTarget != null) {
                    ConfigBuilder.buildJoinConfig(joinTarget.host, joinTarget.port)
                } else {
                    val node = NodeStore.selectedNode(this) ?: return@Thread
                    ConfigBuilder.buildConfig(node, ShareManager.settings())
                }
                Libbox.checkConfig(config)
                server.startOrReloadService(config, OverrideOptions())
                ConnectTrace.mark(this, "core-on")
                updateNotification()
                SelfCheck.runAsync(this)
            } catch (e: Exception) {
                Log.e(TAG, "reload failed", e)
                ConnectTrace.mark(this, "failed:reload:${e.javaClass.simpleName}:${e.message?.take(160)}")
            }
        }.start()
    }

    private fun stopCore() {
        if (CoreState.phase == CoreState.Phase.OFF) {
            stopSelf()
            return
        }
        CoreState.phase = CoreState.Phase.STOPPING
        ConnectTrace.mark(this, "stop-begin")
        Thread {
            try {
                commandServer?.closeService()
            } catch (e: Exception) {
                // ignore
            }
            closeTun()
            CoreState.selfCheck = null
            CoreState.phase = CoreState.Phase.OFF
            ConnectTrace.mark(this, "core-off")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }.start()
    }

    private fun ensureLibboxSetup() {
        // libbox setup is process-global state (paths, stderr redirect);
        // the official client runs it exactly once per process.
        if (!setupDone.compareAndSet(false, true)) return
        try {
            val base = File(filesDir, "hotshare")
            val working = File(base, "box")
            working.mkdirs()
            val options = SetupOptions()
            options.basePath = base.absolutePath
            options.workingPath = working.absolutePath
            options.tempPath = cacheDir.absolutePath
            options.fixAndroidStack = true
            options.logMaxLines = 300
            options.crashReportSource = "hotshare"
            Libbox.setup(options)
        } catch (e: Exception) {
            setupDone.set(false)
            throw e
        }
    }

    // ------------------------------------------------------------------
    // Notification
    // ------------------------------------------------------------------

    private fun startForegroundNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.vpn_channel_name), NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): android.app.Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, HotShareVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val text = if (ShareManager.enabled) {
            R.string.vpn_notification_share
        } else {
            R.string.vpn_notification_on
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_flame)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(text))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, getString(R.string.vpn_stop_action), stopIntent)
            .build()
    }

    // ------------------------------------------------------------------
    // PlatformInterface: TUN
    // ------------------------------------------------------------------

    override fun openTun(options: TunOptions): Int {
        ConnectTrace.mark(this, "open-tun-begin")
        closeTun()
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(if (options.mtu > 0) options.mtu else 1500)
            .setConfigureIntent(
                PendingIntent.getActivity(
                    this, 0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )

        var hasV6 = false
        iteratePrefixes(options.inet4Address) { address, prefix ->
            builder.addAddress(address, prefix)
        }
        iteratePrefixes(options.inet6Address) { address, prefix ->
            hasV6 = true
            builder.addAddress(address, prefix)
        }

        var hasV4Route = false
        iteratePrefixes(options.inet4RouteAddress) { address, prefix ->
            hasV4Route = true
            builder.addRoute(address, prefix)
        }
        if (!hasV4Route) builder.addRoute("0.0.0.0", 0)
        var hasV6Route = false
        iteratePrefixes(options.inet6RouteAddress) { address, prefix ->
            hasV6Route = true
            builder.addRoute(address, prefix)
        }
        if (!hasV6Route && hasV6) builder.addRoute("::", 0)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // The exclude-route API changed names across SDK stubs
            // (addExcludeRoute vs excludeRoute(IpPrefix)); call it
            // reflectively so this compiles and runs on both.
            iteratePrefixes(options.inet4RouteExcludeAddress) { address, prefix ->
                addExcludeRoute(builder, address, prefix)
            }
            iteratePrefixes(options.inet6RouteExcludeAddress) { address, prefix ->
                addExcludeRoute(builder, address, prefix)
            }
        }

        var hasDns = false
        try {
            val dnsServers = options.dnsServerAddress
            while (dnsServers.hasNext()) {
                val server = dnsServers.next()
                try {
                    builder.addDnsServer(server)
                    hasDns = true
                } catch (e: Exception) {
                    // skip invalid server entries
                }
            }
        } catch (e: Exception) {
            // DNS list unavailable: fall through to the default below
        }
        if (!hasDns) builder.addDnsServer("1.1.1.1")

        iterateStrings(options.includePackage) { pkg ->
            try {
                builder.addAllowedApplication(pkg)
            } catch (e: Exception) {
                // unknown package: ignore
            }
        }
        iterateStrings(options.excludePackage) { pkg ->
            try {
                builder.addDisallowedApplication(pkg)
            } catch (e: Exception) {
                // unknown package: ignore
            }
        }

        val pfd = builder.establish()
            ?: throw IllegalStateException("failed to establish VPN interface")
        tunInterface = pfd
        ConnectTrace.mark(this, "open-tun-established")
        return pfd.detachFd()
    }

    private fun closeTun() {
        try {
            tunInterface?.close()
        } catch (e: Exception) {
            // already closed
        }
        tunInterface = null
    }

    private fun addExcludeRoute(builder: Builder, address: String, prefix: Int) {
        try {
            val inetAddress = InetAddress.getByName(address)
            val addMethod = builder.javaClass.methods.firstOrNull {
                it.name == "addExcludeRoute" && it.parameterCount == 2
            }
            if (addMethod != null) {
                addMethod.invoke(builder, inetAddress, prefix)
                return
            }
            val ipPrefixClass = Class.forName("android.net.IpPrefix")
            val constructor = ipPrefixClass.getConstructor(InetAddress::class.java, Int::class.javaPrimitiveType)
            val ipPrefix = constructor.newInstance(inetAddress, prefix)
            val excludeMethod = builder.javaClass.methods.firstOrNull {
                it.name == "excludeRoute" && it.parameterCount == 1
            }
            excludeMethod?.invoke(builder, ipPrefix)
        } catch (e: Exception) {
            // Exclude routes are an optimization; never fail the TUN over one.
        }
    }

    private fun iteratePrefixes(iterator: RoutePrefixIterator?, block: (String, Int) -> Unit) {
        if (iterator == null) return
        while (iterator.hasNext()) {
            val prefix = iterator.next() ?: break
            block(prefix.address(), prefix.prefix())
        }
    }

    private fun iterateStrings(iterator: StringIterator?, block: (String) -> Unit) {
        if (iterator == null) return
        while (iterator.hasNext()) {
            block(iterator.next())
        }
    }

    // ------------------------------------------------------------------
    // PlatformInterface: network plumbing
    // ------------------------------------------------------------------

    override fun localDNSTransport(): LocalDNSTransport? = dnsTransport

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        if (!protect(fd)) throw IllegalStateException("failed to protect socket fd $fd")
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        ConnectTrace.mark(this, "monitor-start")
        interfaceListener = listener
        val connectivity = getSystemService(ConnectivityManager::class.java) ?: return
        // One tracking path for every mode, join included: the core's
        // outbound sockets follow the phone's current default network.
        // In join mode that default network is the friend's hotspot —
        // the user joined it in the system Wi-Fi list before scanning.
        pickUnderlyingNetwork(connectivity)?.let { DefaultNetworkTracker.network = it }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                if (isVpnNetwork(connectivity, network)) return
                DefaultNetworkTracker.network = network
                notifyDefaultInterface(connectivity, network, linkProperties)
            }

            override fun onAvailable(network: Network) {
                if (isVpnNetwork(connectivity, network)) return
                DefaultNetworkTracker.network = network
                val linkProperties = connectivity.getLinkProperties(network)
                if (linkProperties != null) notifyDefaultInterface(connectivity, network, linkProperties)
            }

            override fun onLost(network: Network) {
                if (DefaultNetworkTracker.network == network) {
                    DefaultNetworkTracker.network = null
                    try {
                        listener.updateDefaultInterface("", -1, false, false)
                    } catch (e: Exception) {
                        // listener gone: ignore
                    }
                }
            }
        }
        networkCallback = callback
        // Track the UNDERLYING default network the way the official
        // client does. registerDefaultNetworkCallback reports the VPN
        // network itself as "default" ever since Android P; following
        // it used to poison both the platform DNS transport (its
        // queries looped back into the tunnel and died) and the
        // core's default-interface choice. A request carrying
        // INTERNET + NOT_RESTRICTED never matches a VPN network, so
        // requestNetwork / best-matching keeps us on the physical
        // network underneath the tunnel.
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                connectivity.registerBestMatchingNetworkCallback(request, callback, Handler(mainLooper))
            } else {
                connectivity.requestNetwork(request, callback)
            }
        } catch (e: Exception) {
            Log.w(TAG, "failed to register network callback", e)
            try {
                connectivity.registerDefaultNetworkCallback(callback)
            } catch (ignored: Exception) {
                // no tracking: DNS transport falls back to scanning
            }
        }
        DefaultNetworkTracker.network?.let { network ->
            connectivity.getLinkProperties(network)?.let { notifyDefaultInterface(connectivity, network, it) }
        }
    }

    private fun isVpnNetwork(connectivity: ConnectivityManager, network: Network): Boolean {
        return try {
            connectivity.getNetworkCapabilities(network)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        } catch (e: Exception) {
            false
        }
    }

    /** Best current guess at the physical network underneath any VPN. */
    private fun pickUnderlyingNetwork(connectivity: ConnectivityManager): Network? {
        val active = connectivity.activeNetwork
        if (active != null && !isVpnNetwork(connectivity, active)) return active
        return try {
            connectivity.allNetworks.firstOrNull { network ->
                val caps = connectivity.getNetworkCapabilities(network)
                caps != null &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun notifyDefaultInterface(
        connectivity: ConnectivityManager,
        network: Network,
        linkProperties: LinkProperties
    ) {
        val listener = interfaceListener ?: return
        val name = linkProperties.interfaceName ?: return
        val index = try {
            JavaNetworkInterface.getByName(name)?.index ?: -1
        } catch (e: Exception) {
            -1
        }
        val capabilities = connectivity.getNetworkCapabilities(network)
        val expensive = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true
        try {
            listener.updateDefaultInterface(name, index, expensive, false)
        } catch (e: Exception) {
            // listener gone: ignore
        }
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        networkCallback?.let {
            try {
                connectivity?.unregisterNetworkCallback(it)
            } catch (e: Exception) {
                // already unregistered
            }
        }
        networkCallback = null
        interfaceListener = null
    }

    override fun getInterfaces(): NetworkInterfaceIterator {
        ConnectTrace.mark(this, "get-interfaces")
        val connectivity = getSystemService(ConnectivityManager::class.java)
            ?: return NetworkInterfaceListIterator(emptyList())
        val javaInterfaces = try {
            JavaNetworkInterface.getNetworkInterfaces()?.toList() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
        val result = mutableListOf<BoxNetworkInterface>()
        val networks = try {
            connectivity.allNetworks ?: emptyArray()
        } catch (e: Exception) {
            emptyArray()
        }
        for (network in networks) {
            try {
                val linkProperties = connectivity.getLinkProperties(network) ?: continue
                val capabilities = connectivity.getNetworkCapabilities(network) ?: continue
                val name = linkProperties.interfaceName ?: continue
                val iface = javaInterfaces.find { it.name == name } ?: continue
                val item = BoxNetworkInterface()
                item.index = iface.index
                item.mtu = try {
                    iface.mtu
                } catch (e: Exception) {
                    0
                }
                item.name = name
                item.addresses = StringListIterator(
                    iface.interfaceAddresses.mapNotNull { toPrefix(it) }
                )
                // The core filters usable interfaces by the up flag and
                // looks gateways up in this list; report real flags.
                var flags = 0
                if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    flags = flags or OsConstants.IFF_UP or OsConstants.IFF_RUNNING
                }
                if (iface.isLoopback) flags = flags or OsConstants.IFF_LOOPBACK
                if (iface.isPointToPoint) flags = flags or OsConstants.IFF_POINTOPOINT
                if (iface.supportsMulticast()) flags = flags or OsConstants.IFF_MULTICAST
                item.flags = flags
                item.type = when {
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                        Libbox.InterfaceTypeWIFI
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                        Libbox.InterfaceTypeCellular
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                        Libbox.InterfaceTypeEthernet
                    else -> Libbox.InterfaceTypeOther
                }
                item.dnsServer = StringListIterator(
                    linkProperties.dnsServers.mapNotNull { it.hostAddress }
                )
                item.gateway = StringListIterator(gatewayAddresses(linkProperties))
                item.metered =
                    !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                result += item
            } catch (e: Exception) {
                Log.w(TAG, "failed to describe interface", e)
            }
        }
        return NetworkInterfaceListIterator(result)
    }

    private fun gatewayAddresses(linkProperties: LinkProperties): List<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return emptyList()
        return try {
            linkProperties.routes
                .filter { it.destination.prefixLength == 0 }
                .mapNotNull { it.gateway }
                .filter { !it.isAnyLocalAddress }
                .mapNotNull { it.hostAddress }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * Formats one interface address as "addr/prefix" for the core.
     *
     * IPv6 addresses handed out by the platform carry a scope id, and
     * InetAddress.getHostAddress() renders it as a zone suffix
     * ("fe80::...%wlan0"). The core parses these strings with
     * netip.MustParsePrefix, which PANICS on a zone — a native crash
     * that kills the whole process the moment the core enumerates
     * interfaces while starting. Rebuilding the address from its raw
     * bytes drops the scope (the same trick the official client uses);
     * the extra '%' cut is belt and braces.
     */
    private fun toPrefix(address: InterfaceAddress): String? {
        val inet = address.address ?: return null
        val host = if (inet is Inet6Address) {
            Inet6Address.getByAddress(inet.address).hostAddress
        } else {
            inet.hostAddress
        } ?: return null
        return "${host.substringBefore('%')}/${address.networkPrefixLength}"
    }

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int
    ): ConnectionOwner {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw UnsupportedOperationException("connection owner lookup needs Android 10+")
        }
        val connectivity = getSystemService(ConnectivityManager::class.java)
            ?: throw IllegalStateException("no connectivity service")
        val uid = connectivity.getConnectionOwnerUid(
            ipProtocol,
            java.net.InetSocketAddress(InetAddress.getByName(sourceAddress), sourcePort),
            java.net.InetSocketAddress(InetAddress.getByName(destinationAddress), destinationPort)
        )
        if (uid < 0) throw IllegalStateException("connection owner not found")
        val owner = ConnectionOwner()
        owner.userId = uid
        val packages = packageManager.getPackagesForUid(uid)?.toList() ?: emptyList()
        owner.setAndroidPackageNames(StringListIterator(packages))
        return owner
    }

    override fun underNetworkExtension(): Boolean = false

    override fun includeAllNetworks(): Boolean = false

    override fun readWIFIState(): WIFIState {
        return try {
            val wifi = applicationContext.getSystemService(WifiManager::class.java)
            @Suppress("DEPRECATION")
            val info = wifi?.connectionInfo
            val ssid = info?.ssid?.trim('"') ?: ""
            val bssid = info?.bssid ?: ""
            Libbox.newWIFIState(ssid, bssid)
        } catch (e: Exception) {
            Libbox.newWIFIState("", "")
        }
    }

    override fun clearDNSCache() {
        // Nothing cached on our side.
    }

    override fun sendNotification(notification: Notification) {
        throw UnsupportedOperationException("notifications are handled by the service itself")
    }

    override fun cancelNotification(identifier: String, typeID: Int) {
        throw UnsupportedOperationException("notifications are handled by the service itself")
    }

    override fun startNeighborMonitor(listener: NeighborUpdateListener) {
        // Not needed for this app.
    }

    override fun closeNeighborMonitor(listener: NeighborUpdateListener) {
        // Not needed for this app.
    }

    override fun registerMyInterface(name: String) {
        // Not needed for this app.
    }

    override fun usePlatformShell(): Boolean = false

    override fun checkPlatformShell() {
        throw UnsupportedOperationException("shell is not supported")
    }

    override fun openShellSession(
        user: PlatformUser?,
        command: String,
        environ: StringIterator,
        term: String,
        rows: Int,
        cols: Int
    ): ShellSession {
        throw UnsupportedOperationException("shell is not supported")
    }

    override fun lookupUser(username: String): PlatformUser {
        throw UnsupportedOperationException("shell is not supported")
    }

    override fun lookupSFTPServer(): String {
        throw UnsupportedOperationException("shell is not supported")
    }

    override fun readSystemSSHHostKey(): String {
        throw UnsupportedOperationException("shell is not supported")
    }

    override fun tailscaleHostname(): String = ""

    override fun usePlatformBridge(): Boolean = false

    override fun createBridge(options: BridgeOptions?): BridgeSession {
        throw UnsupportedOperationException("bridge is not supported")
    }

    // ------------------------------------------------------------------
    // CommandServerHandler
    // ------------------------------------------------------------------

    override fun serviceStop() {
        stopCore()
    }

    override fun serviceReload() {
        reloadCore()
    }

    override fun getSystemProxyStatus(): SystemProxyStatus {
        val status = SystemProxyStatus()
        status.enabled = false
        return status
    }

    override fun setSystemProxyEnabled(enabled: Boolean) {
        // System-wide proxy is not part of this app.
    }

    override fun triggerNativeCrash() {
        throw UnsupportedOperationException("not supported")
    }

    override fun writeDebugMessage(message: String) {
        Log.d(TAG, message)
    }

    override fun connectSSHAgent(): Int {
        throw UnsupportedOperationException("not supported")
    }
}
