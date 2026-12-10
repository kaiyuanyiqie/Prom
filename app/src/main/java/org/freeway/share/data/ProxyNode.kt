package org.freeway.share.data

/**
 * One proxy node parsed from a subscription link.
 *
 * The original link is kept verbatim so the outbound builder can re-read
 * every transport detail; [params] carries the query-style parameters in a
 * protocol-neutral way (network, security, sni, host, path, flow, ...).
 */
data class ProxyNode(
    val id: String,
    val name: String,
    // vless | vmess | trojan | shadowsocks | hysteria2 | tuic | anytls | raw
    val protocol: String,
    val address: String,
    val port: Int,
    /** vless/vmess/tuic: uuid. trojan/hysteria2/anytls: password. */
    val credential: String = "",
    /** shadowsocks only. */
    val method: String = "",
    /** Second secret when a protocol needs one (tuic password, hy2 obfs). */
    val credential2: String = "",
    val params: Map<String, String> = emptyMap(),
    val rawLink: String = "",
    /** protocol == "raw": a complete sing-box outbound object as JSON text. */
    val rawOutbound: String = "",
    /**
     * The subscription URL this node came from, or null when it was
     * added by hand (single-link import). Stored JSON from before this
     * field existed deserializes it as null.
     */
    val source: String? = null
) {
    fun displayName(): String = name.ifBlank { "$address:$port" }
}
