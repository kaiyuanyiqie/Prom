package org.freeway.share.core

import android.content.Context
import com.google.gson.JsonParser
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArraySet

/**
 * "Join a friend's share" session state.
 *
 * Joining the friend's Wi-Fi hotspot is NOT this app's job: in real
 * life the friend has already tapped the hotspot in the system Wi-Fi
 * list before opening HotShare. All a session holds is the scanned
 * target — the sharer's gateway address and port. While a session
 * exists, the VPN service builds the join configuration (its only
 * outbound is an HTTP proxy to that address) instead of the node
 * configuration, and the outbound sockets simply follow the phone's
 * current default network — which IS the hotspot, because that is
 * the Wi-Fi the user is connected to. No network specifier, no
 * location permission, no network binding anywhere.
 */
object JoinManager {

    data class Target(
        val host: String,
        val port: Int,
        val name: String
    )

    @Volatile
    var target: Target? = null
        private set

    /** True while a join session exists (starting or joined). */
    val active: Boolean get() = target != null

    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: () -> Unit) {
        listeners -= listener
    }

    private fun emit() {
        for (listener in listeners) {
            try {
                listener()
            } catch (e: Exception) {
                // UI listeners must never break the session
            }
        }
    }

    /**
     * Parse a scanned share code. Returns null when the text is not a
     * HotShare share code (no host). Only host/port/name are read;
     * Wi-Fi credentials are never part of the code anymore (older
     * codes that still carry them are accepted — the extra fields
     * are simply ignored).
     */
    fun parseQr(text: String): Target? {
        return try {
            val json = JsonParser.parseString(text.trim()).asJsonObject
            val host = json.get("host")?.takeIf { !it.isJsonNull }?.asString
                ?.takeIf { it.isNotBlank() } ?: return null
            val port = try {
                json.get("port")?.asInt ?: ShareManager.SHARE_PORT
            } catch (e: Exception) {
                ShareManager.SHARE_PORT
            }
            val name = when {
                json.has("name") && !json.get("name").isJsonNull ->
                    json.get("name").asString
                json.has("from") && !json.get("from").isJsonNull ->
                    json.get("from").asString
                else -> ""
            }
            Target(host = host, port = port, name = name)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Pre-flight reachability probe for a scanned target: a plain
     * TCP connect to host:port on the phone's CURRENT network.
     * The share entry only exists on the sharer's hotspot LAN, so
     * when the joiner is not connected to that hotspot this connect
     * cannot succeed — which is exactly the case the caller must
     * call out BEFORE starting a tunnel that could never work.
     * Blocking; call off the main thread. ~3s timeout.
     */
    fun probeReachable(target: Target, timeoutMs: Int = 3000): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(target.host, target.port), timeoutMs)
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    /** Start a session: remember the target; the caller starts the VPN. */
    fun begin(context: Context, target: Target) {
        this.target = target
        ConnectTrace.mark(context, "join:begin:${target.host}:${target.port}")
        emit()
    }

    /**
     * End the session: forget the target and stop the VPN (it is
     * running the join config). There is nothing else to tear down —
     * the Wi-Fi connection belongs to the system, not to us.
     */
    fun disconnect(context: Context) {
        val wasActive = active
        target = null
        if (wasActive) {
            ConnectTrace.mark(context, "join:disconnect")
            if (CoreState.isOn || CoreState.isBusy) {
                HotShareVpnService.stop(context)
            }
        }
        emit()
    }
}
