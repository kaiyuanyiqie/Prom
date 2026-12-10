package org.freeway.share.data

import android.util.Base64
import com.google.gson.JsonParser
import java.net.URLDecoder
import java.util.UUID

/**
 * Parses subscription content (base64 blob or plain link lines) and single
 * share links for vless / vmess / trojan / shadowsocks.
 */
object SubParser {

    fun parseSubscription(content: String): List<ProxyNode> {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return emptyList()
        // A sing-box JSON configuration pasted/fetched as a subscription.
        if (trimmed.startsWith("{")) {
            parseSingBoxJson(trimmed)?.let { if (it.isNotEmpty()) return it }
        }
        val plain = decodeIfBase64(trimmed) ?: trimmed
        return plain.lineSequence()
            .map { it.trim() }
            .filter { it.contains("://") }
            .mapNotNull { parseSingle(it) }
            .toList()
    }

    fun parseSingle(link: String): ProxyNode? = try {
        when {
            link.startsWith("vless://") -> parseUriLink(link, "vless")
            link.startsWith("trojan://") -> parseUriLink(link, "trojan")
            link.startsWith("anytls://") -> parseUriLink(link, "anytls")
            link.startsWith("hysteria2://") || link.startsWith("hy2://") -> parseHysteria2(link)
            link.startsWith("tuic://") -> parseTuic(link)
            link.startsWith("vmess://") -> parseVmess(link)
            link.startsWith("ss://") -> parseShadowsocks(link)
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    /** Extract proxy outbounds from a full sing-box JSON configuration. */
    private fun parseSingBoxJson(text: String): List<ProxyNode>? = try {
        val root = JsonParser.parseString(text).asJsonObject
        val outbounds = root.getAsJsonArray("outbounds") ?: return null
        val supported = setOf(
            "vless", "vmess", "trojan", "shadowsocks", "hysteria", "hysteria2",
            "tuic", "anytls", "wireguard"
        )
        val nodes = mutableListOf<ProxyNode>()
        for (el in outbounds) {
            val ob = el.asJsonObject
            val type = ob.get("type")?.asString ?: continue
            if (type !in supported) continue
            val server = ob.get("server")?.asString ?: continue
            val port = ob.get("server_port")?.asInt ?: continue
            val tag = ob.get("tag")?.asString ?: type
            nodes += ProxyNode(
                id = UUID.randomUUID().toString(),
                name = tag,
                protocol = "raw",
                address = server,
                port = port,
                rawOutbound = ob.toString()
            )
        }
        nodes
    } catch (e: Exception) {
        null
    }

    /** hysteria2://password@host:port?obfs=..&obfs-password=..&insecure=1&sni=..#name */
    private fun parseHysteria2(link: String): ProxyNode? {
        val node = parseUriLink(link.replaceFirst("hy2://", "hysteria2://"), "hysteria2")
            ?: return null
        val params = node.params.toMutableMap()
        val obfsPassword = params.remove("obfs-password") ?: params.remove("obfs_password") ?: ""
        return node.copy(credential2 = obfsPassword, params = params)
    }

    /** tuic://uuid:password@host:port?congestion_control=..&sni=..&alpn=..#name */
    private fun parseTuic(link: String): ProxyNode? {
        val rest = link.substringAfter("://")
        val name = urlDecode(rest.substringAfter("#", ""))
        val main = rest.substringBefore("#")
        val query = main.substringAfter("?", "")
        val authority = main.substringBefore("?")
        val at = authority.lastIndexOf('@')
        if (at < 0) return null
        val userInfo = urlDecode(authority.substring(0, at))
        val uuid = userInfo.substringBefore(":")
        val password = userInfo.substringAfter(":", "")
        val (host, port) = splitHostPort(authority.substring(at + 1)) ?: return null
        return ProxyNode(
            id = UUID.randomUUID().toString(),
            name = name,
            protocol = "tuic",
            address = host,
            port = port,
            credential = uuid,
            credential2 = password,
            params = parseQuery(query),
            rawLink = link
        )
    }

    /** vless://uuid@host:port?params#name and trojan://password@host:port?params#name */
    private fun parseUriLink(link: String, protocol: String): ProxyNode? {
        val rest = link.substringAfter("://")
        val name = urlDecode(rest.substringAfter("#", ""))
        val main = rest.substringBefore("#")
        val query = main.substringAfter("?", "")
        val authority = main.substringBefore("?")
        val at = authority.lastIndexOf('@')
        if (at < 0) return null
        val credential = urlDecode(authority.substring(0, at))
        val hostPort = authority.substring(at + 1)
        val (host, port) = splitHostPort(hostPort) ?: return null
        val params = parseQuery(query).toMutableMap()
        // Normalise a couple of well-known aliases.
        params["encryption"]?.let { if (it == "none") params.remove("encryption") }
        return ProxyNode(
            id = UUID.randomUUID().toString(),
            name = name,
            protocol = protocol,
            address = host,
            port = port,
            credential = credential,
            params = params,
            rawLink = link
        )
    }

    private fun parseVmess(link: String): ProxyNode? {
        val body = link.substringAfter("vmess://").substringBefore("#")
        val jsonText = decodeBase64(body) ?: return null
        val obj = JsonParser.parseString(jsonText).asJsonObject
        fun s(key: String): String = obj.get(key)?.takeIf { !it.isJsonNull }?.asString ?: ""
        val port = s("port").toIntOrNull() ?: return null
        val params = mutableMapOf<String, String>()
        fun put(key: String, value: String) { if (value.isNotEmpty()) params[key] = value }
        put("network", s("net"))
        put("headerType", s("type"))
        put("host", s("host"))
        put("path", s("path"))
        val tls = s("tls")
        if (tls.isNotEmpty() && tls != "none") params["security"] = tls
        put("sni", s("sni"))
        put("alpn", s("alpn"))
        put("fingerprint", s("fp"))
        put("alterId", s("aid"))
        return ProxyNode(
            id = UUID.randomUUID().toString(),
            name = s("ps"),
            protocol = "vmess",
            address = s("add"),
            port = port,
            credential = s("id"),
            params = params,
            rawLink = link
        )
    }

    private fun parseShadowsocks(link: String): ProxyNode? {
        val rest = link.substringAfter("ss://")
        val name = urlDecode(rest.substringAfter("#", ""))
        val main = rest.substringBefore("#").substringBefore("?")
        var method = ""
        var password = ""
        var hostPort: String
        if (main.contains("@")) {
            // ss://base64(method:password)@host:port
            val at = main.lastIndexOf('@')
            val userInfo = decodeBase64(main.substring(0, at)) ?: urlDecode(main.substring(0, at))
            method = userInfo.substringBefore(":")
            password = userInfo.substringAfter(":", "")
            hostPort = main.substring(at + 1)
        } else {
            // ss://base64(method:password@host:port)
            val decoded = decodeBase64(main) ?: return null
            val at = decoded.lastIndexOf('@')
            if (at < 0) return null
            val userInfo = decoded.substring(0, at)
            method = userInfo.substringBefore(":")
            password = userInfo.substringAfter(":", "")
            hostPort = decoded.substring(at + 1)
        }
        val (host, port) = splitHostPort(hostPort) ?: return null
        return ProxyNode(
            id = UUID.randomUUID().toString(),
            name = name,
            protocol = "shadowsocks",
            address = host,
            port = port,
            credential = password,
            method = method,
            rawLink = link
        )
    }

    private fun splitHostPort(hostPort: String): Pair<String, Int>? {
        val hp = hostPort.trim().trimEnd('/')
        return if (hp.startsWith("[")) {
            val close = hp.indexOf(']')
            if (close < 0) return null
            val host = hp.substring(1, close)
            val port = hp.substring(close + 2).toIntOrNull() ?: return null
            host to port
        } else {
            val idx = hp.lastIndexOf(':')
            if (idx < 0) return null
            val port = hp.substring(idx + 1).toIntOrNull() ?: return null
            hp.substring(0, idx) to port
        }
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isEmpty()) return emptyMap()
        val map = mutableMapOf<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val k = pair.substringBefore("=")
            val v = if (pair.contains("=")) urlDecode(pair.substringAfter("=")) else ""
            map[k] = v
        }
        return map
    }

    private fun decodeIfBase64(text: String): String? {
        val compact = text.replace(Regex("\\s"), "")
        if (!compact.matches(Regex("[A-Za-z0-9+/=_-]+"))) return null
        val decoded = decodeBase64(compact) ?: return null
        return if (decoded.contains("://")) decoded else null
    }

    private fun decodeBase64(text: String): String? = try {
        val normalized = text.trim().replace('-', '+').replace('_', '/')
        val padded = normalized + "=".repeat((4 - normalized.length % 4) % 4)
        String(Base64.decode(padded, Base64.DEFAULT), Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }

    private fun urlDecode(text: String): String = try {
        URLDecoder.decode(text, "UTF-8")
    } catch (e: Exception) {
        text
    }
}
