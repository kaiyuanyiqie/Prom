package org.freeway.share.core

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.freeway.share.data.ProxyNode

/** Snapshot of the share feature used when (re)building a configuration. */
data class ShareSettings(
    val enabled: Boolean = false,
    val port: Int = ShareManager.SHARE_PORT
)

/**
 * Builds sing-box configuration JSON: a TUN inbound for this phone, an
 * optional mixed inbound for friends on the same hotspot/LAN (accepts
 * HTTP proxy and SOCKS5 on the same port, never authenticated — the
 * joiner's built-in Wi-Fi proxy settings speak HTTP proxy and have no
 * credential fields), and the selected node as the main outbound.
 */
object ConfigBuilder {

    const val TAG_PROXY = "proxy"
    private const val TAG_TUN = "tun"
    private const val TAG_SHARE = "share"

    fun buildConfig(node: ProxyNode, share: ShareSettings): String {
        val root = JsonObject()
        root.add("log", JsonObject().apply {
            addProperty("level", "warn")
            addProperty("timestamp", true)
        })
        root.add("dns", JsonObject().apply {
            add("servers", JsonArray().apply {
                // Remote DNS rides the tunnel out: carrier DNS in the
                // user's networks pollutes or drops foreign lookups,
                // which used to leave the tunnel "connected but no
                // internet". Local (platform) DNS stays as bootstrap.
                add(JsonObject().apply {
                    addProperty("type", "https")
                    addProperty("tag", "remote")
                    addProperty("server", "dns.google")
                    addProperty("detour", TAG_PROXY)
                })
                add(JsonObject().apply {
                    addProperty("type", "local")
                    addProperty("tag", "local")
                })
            })
            addProperty("final", "remote")
            addProperty("strategy", "prefer_ipv4")
        })

        val inbounds = JsonArray()
        inbounds.add(JsonObject().apply {
            addProperty("type", "tun")
            addProperty("tag", TAG_TUN)
            add("address", JsonArray().apply { add("172.19.0.1/30") })
            addProperty("mtu", 1500)
            addProperty("auto_route", true)
            addProperty("strict_route", true)
            addProperty("stack", "mixed")
        })
        if (share.enabled) {
            inbounds.add(JsonObject().apply {
                // "mixed" = HTTP proxy + SOCKS5 on one port. The joiner
                // side uses the phone's built-in Wi-Fi proxy settings,
                // which speak HTTP proxy (CONNECT) only — a SOCKS-only
                // inbound can never work for them. No auth, ever.
                addProperty("type", "mixed")
                addProperty("tag", TAG_SHARE)
                addProperty("listen", "0.0.0.0")
                addProperty("listen_port", share.port)
            })
        }
        root.add("inbounds", inbounds)

        val outbounds = JsonArray()
        outbounds.add(outboundFor(node, TAG_PROXY))
        outbounds.add(JsonObject().apply {
            addProperty("type", "direct")
            addProperty("tag", "direct")
        })
        // Note: no "dns" outbound here — that type was removed in
        // sing-box 1.13; DNS is handled by the hijack-dns route rule.
        root.add("outbounds", outbounds)

        root.add("route", JsonObject().apply {
            val rules = JsonArray()
            if (share.enabled) {
                rules.add(JsonObject().apply {
                    add("inbound", JsonArray().apply { add(TAG_SHARE) })
                    addProperty("outbound", TAG_PROXY)
                })
            }
            rules.add(JsonObject().apply {
                addProperty("protocol", "dns")
                addProperty("action", "hijack-dns")
            })
            rules.add(JsonObject().apply {
                addProperty("ip_is_private", true)
                addProperty("outbound", "direct")
            })
            add("rules", rules)
            addProperty("final", TAG_PROXY)
            addProperty("auto_detect_interface", true)
            // Resolving the proxy server's own address must not depend
            // on the tunnel it is about to build: outbound dials
            // resolve through the local (platform) DNS by default.
            addProperty("default_domain_resolver", "local")
        })
        return root.toString()
    }

    /**
     * Configuration for "join a friend's share": same TUN/DNS skeleton
     * as [buildConfig], but the only way out is an HTTP proxy to the
     * sharer's mixed entry (host:port). The sharer's entry accepts
     * HTTP proxy and SOCKS5 on the same port; HTTP is used because it
     * is what the whole joiner scenario is built around. No share
     * inbound of our own in this mode.
     */
    fun buildJoinConfig(host: String, port: Int): String {
        val root = JsonObject()
        root.add("log", JsonObject().apply {
            addProperty("level", "warn")
            addProperty("timestamp", true)
        })
        root.add("dns", JsonObject().apply {
            add("servers", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("type", "https")
                    addProperty("tag", "remote")
                    addProperty("server", "dns.google")
                    addProperty("detour", TAG_PROXY)
                })
                add(JsonObject().apply {
                    addProperty("type", "local")
                    addProperty("tag", "local")
                })
            })
            addProperty("final", "remote")
            addProperty("strategy", "prefer_ipv4")
        })

        val inbounds = JsonArray()
        inbounds.add(JsonObject().apply {
            addProperty("type", "tun")
            addProperty("tag", TAG_TUN)
            add("address", JsonArray().apply { add("172.19.0.1/30") })
            addProperty("mtu", 1500)
            addProperty("auto_route", true)
            addProperty("strict_route", true)
            addProperty("stack", "mixed")
        })
        root.add("inbounds", inbounds)

        val outbounds = JsonArray()
        outbounds.add(JsonObject().apply {
            addProperty("type", "http")
            addProperty("tag", TAG_PROXY)
            addProperty("server", host)
            addProperty("server_port", port)
        })
        outbounds.add(JsonObject().apply {
            addProperty("type", "direct")
            addProperty("tag", "direct")
        })
        root.add("outbounds", outbounds)

        root.add("route", JsonObject().apply {
            val rules = JsonArray()
            rules.add(JsonObject().apply {
                addProperty("protocol", "dns")
                addProperty("action", "hijack-dns")
            })
            rules.add(JsonObject().apply {
                addProperty("ip_is_private", true)
                addProperty("outbound", "direct")
            })
            add("rules", rules)
            addProperty("final", TAG_PROXY)
            addProperty("auto_detect_interface", true)
            addProperty("default_domain_resolver", "local")
        })
        return root.toString()
    }

    /** Convert one parsed node into a sing-box outbound object. */
    fun outboundFor(node: ProxyNode, tag: String): JsonObject {
        if (node.protocol == "raw") {
            val ob = JsonParser.parseString(node.rawOutbound).asJsonObject
            ob.addProperty("tag", tag)
            return ob
        }
        val p = node.params
        val ob = JsonObject()
        ob.addProperty("tag", tag)
        ob.addProperty("server", node.address)
        ob.addProperty("server_port", node.port)
        when (node.protocol) {
            "vless" -> {
                ob.addProperty("type", "vless")
                ob.addProperty("uuid", node.credential)
                p["flow"]?.takeIf { it.isNotEmpty() }?.let { ob.addProperty("flow", it) }
                addTransport(ob, p)
                addTls(ob, p)
            }
            "vmess" -> {
                ob.addProperty("type", "vmess")
                ob.addProperty("uuid", node.credential)
                ob.addProperty("alter_id", p["alterId"]?.toIntOrNull() ?: 0)
                ob.addProperty("security", "auto")
                addTransport(ob, p)
                addTls(ob, p)
            }
            "trojan" -> {
                ob.addProperty("type", "trojan")
                ob.addProperty("password", node.credential)
                addTransport(ob, p)
                addTls(ob, p, defaultOn = true)
            }
            "shadowsocks" -> {
                ob.addProperty("type", "shadowsocks")
                ob.addProperty("method", node.method)
                ob.addProperty("password", node.credential)
            }
            "hysteria2" -> {
                ob.addProperty("type", "hysteria2")
                ob.addProperty("password", node.credential)
                val obfsType = p["obfs"]
                if (!obfsType.isNullOrEmpty() && node.credential2.isNotEmpty()) {
                    ob.add("obfs", JsonObject().apply {
                        addProperty("type", obfsType)
                        addProperty("password", node.credential2)
                    })
                }
                addTls(ob, p, defaultOn = true, defaultAlpn = listOf("h3"))
            }
            "tuic" -> {
                ob.addProperty("type", "tuic")
                ob.addProperty("uuid", node.credential)
                ob.addProperty("password", node.credential2)
                ob.addProperty("congestion_control", p["congestion_control"] ?: "bbr")
                (p["udp_relay_mode"] ?: p["udpRelayMode"])?.let { ob.addProperty("udp_relay_mode", it) }
                addTls(ob, p, defaultOn = true, defaultAlpn = listOf("h3"))
            }
            "anytls" -> {
                ob.addProperty("type", "anytls")
                ob.addProperty("password", node.credential)
                addTls(ob, p, defaultOn = true)
            }
            else -> {
                ob.addProperty("type", "socks")
            }
        }
        return ob
    }

    private fun addTransport(ob: JsonObject, p: Map<String, String>) {
        val network = (p["network"] ?: p["type"] ?: "tcp").lowercase()
        val transport = JsonObject()
        when (network) {
            "ws", "websocket" -> {
                transport.addProperty("type", "ws")
                p["path"]?.let { transport.addProperty("path", it) }
                val host = p["host"]
                if (!host.isNullOrEmpty()) {
                    transport.add("headers", JsonObject().apply { addProperty("Host", host) })
                }
            }
            "grpc" -> {
                transport.addProperty("type", "grpc")
                (p["serviceName"] ?: p["service_name"])?.let { transport.addProperty("service_name", it) }
            }
            "httpupgrade" -> {
                transport.addProperty("type", "httpupgrade")
                p["path"]?.let { transport.addProperty("path", it) }
                p["host"]?.let { transport.addProperty("host", it) }
            }
            "http", "h2" -> {
                transport.addProperty("type", "http")
                p["path"]?.let { transport.addProperty("path", it) }
                val host = p["host"]
                if (!host.isNullOrEmpty()) {
                    transport.add("host", JsonArray().apply {
                        host.split(",").forEach { add(it.trim()) }
                    })
                }
            }
            "quic" -> transport.addProperty("type", "quic")
            else -> return // tcp / raw: no transport block
        }
        ob.add("transport", transport)
    }

    private fun addTls(
        ob: JsonObject,
        p: Map<String, String>,
        defaultOn: Boolean = false,
        defaultAlpn: List<String> = emptyList()
    ) {
        val security = (p["security"] ?: "").lowercase()
        val isReality = security == "reality"
        val isTls = security == "tls" || security == "xtls" || isReality
        if (!isTls && !defaultOn) return
        val tls = JsonObject()
        tls.addProperty("enabled", true)
        val serverName = p["sni"] ?: p["serverName"] ?: p["host"]
        if (!serverName.isNullOrEmpty()) tls.addProperty("server_name", serverName)
        val alpn = p["alpn"]?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?: defaultAlpn
        if (alpn.isNotEmpty()) {
            tls.add("alpn", JsonArray().apply { alpn.forEach { add(it) } })
        }
        val insecure = p["allowInsecure"] == "1" || p["allowInsecure"] == "true" ||
            p["insecure"] == "1" || p["insecure"] == "true"
        if (insecure) tls.addProperty("insecure", true)
        val fingerprint = p["fingerprint"] ?: p["fp"]
        if (!fingerprint.isNullOrEmpty() || isReality) {
            tls.add("utls", JsonObject().apply {
                addProperty("enabled", true)
                addProperty("fingerprint", if (fingerprint.isNullOrEmpty()) "chrome" else fingerprint)
            })
        }
        if (isReality) {
            tls.add("reality", JsonObject().apply {
                addProperty("enabled", true)
                (p["publicKey"] ?: p["pbk"])?.let { addProperty("public_key", it) }
                (p["shortId"] ?: p["sid"])?.let { addProperty("short_id", it) }
            })
        }
        ob.add("tls", tls)
    }
}
