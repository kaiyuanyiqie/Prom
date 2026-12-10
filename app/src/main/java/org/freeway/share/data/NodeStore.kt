package org.freeway.share.data

import android.content.Context
import android.net.Uri
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/** One imported subscription: where it came from plus a display title. */
data class Subscription(
    val url: String,
    val title: String = ""
) {
    fun displayTitle(): String = title.ifBlank { url }
}

/** Persists the node list, the selected node and the subscriptions. */
object NodeStore {
    private const val PREFS = "hotshare_store"
    private const val KEY_NODES = "nodes_json"
    private const val KEY_SELECTED = "selected_id"
    private const val KEY_SUB_URL = "sub_url"
    private const val KEY_SUBS = "subs_json"
    private const val KEY_MIGRATED = "subs_migrated"

    private val gson = Gson()

    fun loadNodes(context: Context): MutableList<ProxyNode> {
        val json = prefs(context).getString(KEY_NODES, null) ?: return mutableListOf()
        return try {
            val type = object : TypeToken<MutableList<ProxyNode>>() {}.type
            gson.fromJson(json, type) ?: mutableListOf()
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    fun saveNodes(context: Context, nodes: List<ProxyNode>) {
        prefs(context).edit().putString(KEY_NODES, gson.toJson(nodes)).apply()
    }

    /** Append one node (single-link import); selects it afterwards. */
    fun addNode(context: Context, node: ProxyNode) {
        val nodes = loadNodes(context)
        nodes.removeAll { it.id == node.id }
        nodes.add(node)
        saveNodes(context, nodes)
        setSelectedId(context, node.id)
    }

    /** Replace the whole list with freshly pasted subscription content. */
    fun replaceAll(context: Context, nodes: List<ProxyNode>) {
        saveNodes(context, nodes)
        if (nodes.none { it.id == selectedId(context) }) {
            setSelectedId(context, nodes.firstOrNull()?.id)
        }
    }

    /** Remove one node; the selection falls back if it pointed at it. */
    fun deleteNode(context: Context, id: String) {
        val nodes = loadNodes(context)
        val remaining = nodes.filter { it.id != id }
        if (remaining.size == nodes.size) return
        saveNodes(context, remaining)
        fixSelection(context, remaining)
    }

    // ------------------------------------------------------------------
    // Subscriptions
    // ------------------------------------------------------------------

    fun loadSubscriptions(context: Context): MutableList<Subscription> {
        migrateLegacySubscription(context)
        return readSubscriptions(context)
    }

    private fun readSubscriptions(context: Context): MutableList<Subscription> {
        val json = prefs(context).getString(KEY_SUBS, null) ?: return mutableListOf()
        return try {
            val type = object : TypeToken<MutableList<Subscription>>() {}.type
            gson.fromJson(json, type) ?: mutableListOf()
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    private fun saveSubscriptions(context: Context, subs: List<Subscription>) {
        prefs(context).edit().putString(KEY_SUBS, gson.toJson(subs)).apply()
    }

    /**
     * Merge a freshly fetched subscription into the store: nodes that
     * came from this URL are replaced by the new set; nodes from other
     * subscriptions and hand-added nodes are kept.
     */
    fun importSubscription(context: Context, url: String, fresh: List<ProxyNode>) {
        migrateLegacySubscription(context)
        val tagged = fresh.map { it.copy(source = url) }
        val merged = loadNodes(context).filter { it.source != url } + tagged
        saveNodes(context, merged)
        val subs = readSubscriptions(context)
        val entry = Subscription(url, titleFor(url))
        val index = subs.indexOfFirst { it.url == url }
        if (index >= 0) subs[index] = entry else subs.add(entry)
        saveSubscriptions(context, subs)
        setSubUrl(context, url)
        // Refreshed nodes carry new ids, so a selection pointing at
        // this subscription's old set has to be re-anchored: prefer
        // the first node of the fresh set, else the first node left.
        val selected = selectedId(context)
        if (selected != null && merged.none { it.id == selected }) {
            setSelectedId(context, tagged.firstOrNull()?.id ?: merged.firstOrNull()?.id)
        }
    }

    /** Remove one subscription and every node that came from it. */
    fun removeSubscription(context: Context, url: String) {
        saveSubscriptions(context, readSubscriptions(context).filter { it.url != url })
        val remaining = loadNodes(context).filter { it.source != url }
        saveNodes(context, remaining)
        if (subUrl(context) == url) setSubUrl(context, "")
        fixSelection(context, remaining)
    }

    /** Wipe every subscription and node (subscription management). */
    fun clearAll(context: Context) {
        saveNodes(context, emptyList())
        saveSubscriptions(context, emptyList())
        setSubUrl(context, "")
        setSelectedId(context, null)
    }

    /**
     * One-time migration for installs from before subscriptions were
     * tracked as a list: the single legacy subscription URL becomes a
     * registry entry, and the untagged nodes in the list (which could
     * only have come from that import) are attributed to it.
     */
    private fun migrateLegacySubscription(context: Context) {
        val p = prefs(context)
        if (p.getBoolean(KEY_MIGRATED, false)) return
        p.edit().putBoolean(KEY_MIGRATED, true).apply()
        val legacy = subUrl(context)
        if (legacy.isBlank()) return
        val subs = readSubscriptions(context)
        if (subs.none { it.url == legacy }) {
            subs.add(0, Subscription(legacy, titleFor(legacy)))
            saveSubscriptions(context, subs)
        }
        val nodes = loadNodes(context)
        if (nodes.any { it.source.isNullOrBlank() }) {
            saveNodes(context, nodes.map {
                if (it.source.isNullOrBlank()) it.copy(source = legacy) else it
            })
        }
    }

    private fun titleFor(url: String): String =
        try {
            Uri.parse(url).host?.takeIf { it.isNotBlank() } ?: url
        } catch (e: Exception) {
            url
        }

    /** Keep the selection pointing at a live node after list surgery. */
    private fun fixSelection(context: Context, nodes: List<ProxyNode>) {
        val selected = selectedId(context) ?: return
        if (nodes.none { it.id == selected }) {
            setSelectedId(context, nodes.firstOrNull()?.id)
        }
    }

    // ------------------------------------------------------------------
    // Selection + legacy single subscription URL
    // ------------------------------------------------------------------

    fun selectedId(context: Context): String? =
        prefs(context).getString(KEY_SELECTED, null)

    fun setSelectedId(context: Context, id: String?) {
        prefs(context).edit().putString(KEY_SELECTED, id).apply()
    }

    fun selectedNode(context: Context): ProxyNode? {
        val id = selectedId(context) ?: return null
        return loadNodes(context).firstOrNull { it.id == id }
    }

    fun subUrl(context: Context): String =
        prefs(context).getString(KEY_SUB_URL, "") ?: ""

    fun setSubUrl(context: Context, url: String) {
        prefs(context).edit().putString(KEY_SUB_URL, url).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
