package org.freeway.share.ui

import android.content.Context
import android.content.Intent
import org.freeway.share.data.NodeStore
import org.freeway.share.data.ProxyNode
import org.freeway.share.data.SubParser
import org.freeway.share.data.SubscriptionFetcher

/**
 * Shared import flow: given pasted/scanned text (a subscription URL, raw
 * subscription content, or a single share link), fetch + parse + store.
 * Returns the number of nodes imported.
 */
object ImportHelper {

    suspend fun importFromText(context: Context, text: String): Int {
        val trimmed = text.trim()
        require(trimmed.isNotEmpty()) { "empty" }
        if (isSingleHttpUrl(trimmed)) {
            val content = SubscriptionFetcher.fetch(trimmed)
            val parsed = SubParser.parseSubscription(content)
            require(parsed.isNotEmpty()) { "no nodes" }
            // A URL import registers a subscription: its nodes are
            // tagged with the URL and merged with what is already
            // there, so several subscriptions can live side by side.
            NodeStore.importSubscription(context, trimmed, parsed)
            return parsed.size
        }
        val nodes = SubParser.parseSubscription(trimmed)
        require(nodes.isNotEmpty()) { "no nodes" }
        NodeStore.replaceAll(context, nodes)
        return nodes.size
    }

    /** Re-fetch one subscription and swap in its fresh node set. */
    suspend fun refreshSubscription(context: Context, url: String): Int {
        val content = SubscriptionFetcher.fetch(url)
        val parsed = SubParser.parseSubscription(content)
        require(parsed.isNotEmpty()) { "no nodes" }
        NodeStore.importSubscription(context, url, parsed)
        return parsed.size
    }

    /**
     * Import exactly one share link (vless://, vmess://, trojan://, ss://,
     * hysteria2://, tuic://, ...). Appends to the existing list and
     * selects the new node. Throws when the link cannot be parsed.
     */
    fun importSingleNode(context: Context, text: String): ProxyNode {
        val trimmed = text.trim()
        require(trimmed.isNotEmpty()) { "empty" }
        val node = SubParser.parseSingle(trimmed)
            ?: throw IllegalStateException("unparseable link")
        NodeStore.addNode(context, node)
        return node
    }

    /** After a successful import we always land on the node list, testing right away. */
    fun openNodeListAfterImport(context: Context) {
        val intent = Intent(context, NodeListActivity::class.java)
            .putExtra(NodeListActivity.EXTRA_AUTO_TEST, true)
        context.startActivity(intent)
    }

    private fun isSingleHttpUrl(text: String): Boolean =
        (text.startsWith("http://") || text.startsWith("https://")) &&
            !text.contains('\n') && text.indexOf("://", startIndex = 10) < 0
}
