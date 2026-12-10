package org.freeway.share.core

import android.content.Context
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * State of the "share with friends" feature: a mixed (HTTP + SOCKS5)
 * entry on the hotspot/LAN, port [SHARE_PORT], never authenticated —
 * friends' built-in Wi-Fi proxy settings only speak HTTP proxy and
 * have no username/password fields at all, so the hotspot's own Wi-Fi
 * password is the only gate.
 *
 * The address friends connect to is the hotspot gateway address of
 * THIS phone. It is detected once when sharing is turned on and then
 * frozen for the whole share session: leaving and re-entering the
 * share page must show the same address, because that is the address
 * friends already typed into their phones. It is only re-detected
 * when sharing is stopped and started again.
 */
object ShareManager {
    const val SHARE_PORT = 10809
    private const val PREFS = "hotshare_share"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_HOST = "session_host"
    private const val KEY_SESSION_AT = "session_started_at"

    @Volatile
    var enabled: Boolean = false
        private set

    /** Hotspot gateway address frozen at share start; null = no AP interface found. */
    @Volatile
    var sessionHost: String? = null
        private set

    /** When the current share session started (0 = not sharing). */
    @Volatile
    var sessionStartedAt: Long = 0L
        private set

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        enabled = prefs.getBoolean(KEY_ENABLED, false)
        sessionHost = prefs.getString(KEY_HOST, null)?.takeIf { it.isNotEmpty() }
        sessionStartedAt = prefs.getLong(KEY_SESSION_AT, 0L)
        // Stale keys from removed features: v0.1.5's password
        // protection and v0.1.6's hotspot-credential fields (the QR
        // no longer carries Wi-Fi credentials — joining the hotspot
        // is the system Wi-Fi list's job, not this app's).
        val stale = listOf(
            "auth_enabled", "username", "password",
            "hotspot_ssid", "hotspot_pass"
        )
        if (stale.any { prefs.contains(it) }) {
            val edit = prefs.edit()
            for (key in stale) edit.remove(key)
            edit.apply()
        }
    }

    /** Turn sharing on; the gateway address is detected now and frozen. */
    fun start(context: Context): ShareSettings {
        enabled = true
        sessionHost = detectHotspotAddress(context)
        sessionStartedAt = System.currentTimeMillis()
        persist(context)
        return settings()
    }

    /** Turn sharing off; the frozen address is dropped with the session. */
    fun stop(context: Context) {
        enabled = false
        sessionHost = null
        sessionStartedAt = 0L
        persist(context)
    }

    fun settings(): ShareSettings = ShareSettings(
        enabled = enabled,
        port = SHARE_PORT
    )

    private fun persist(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, enabled)
            .putString(KEY_HOST, sessionHost ?: "")
            .putLong(KEY_SESSION_AT, sessionStartedAt)
            .apply()
    }

    /**
     * The hotspot gateway address of this phone, or null when no
     * AP-mode interface is up (hotspot not turned on yet).
     *
     * Only AP/tethering interfaces count: names like ap0 / ap1,
     * swlan* (Samsung soft-AP), softap*, or a secondary wlan1/wlan2
     * (the AP radio on many phones while wlan0 stays the station).
     * The upstream Wi-Fi station address and cellular addresses are
     * never returned — friends cannot reach those. As a last resort,
     * wlan0 itself is accepted when the phone is not associated with
     * any Wi-Fi network (single-radio phones run the AP on wlan0).
     */
    fun detectHotspotAddress(context: Context): String? {
        val wifiNotAssociated = try {
            val wifi = context.applicationContext
                .getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            wifi != null && wifi.connectionInfo?.networkId == -1
        } catch (e: Exception) {
            false
        }
        return try {
            var wlan0Candidate: String? = null
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                if (name.contains("p2p")) continue
                var ip: String? = null
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        ip = addr.hostAddress
                        break
                    }
                }
                val address = ip ?: continue
                when {
                    name.startsWith("ap") || name.startsWith("swlan") ||
                        name.startsWith("softap") || name.contains("hotspot") ->
                        return address
                    name.matches(Regex("wlan[1-9][0-9]*")) -> return address
                    name == "wlan0" && wifiNotAssociated -> wlan0Candidate = address
                }
            }
            wlan0Candidate
        } catch (e: Exception) {
            null
        }
    }
}
