package org.freeway.share.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import org.freeway.share.R
import org.freeway.share.core.ThemeManager
import org.freeway.share.core.themeColor
import org.freeway.share.data.NodeStore
import org.freeway.share.data.ProxyNode
import org.freeway.share.data.SubscriptionFetcher

/**
 * Node list. Right after an import we land here and immediately measure
 * every node, then pick the fastest one automatically.
 */
class NodeListActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_AUTO_TEST = "auto_test"
    }

    private lateinit var listView: ListView
    private lateinit var statusText: TextView
    private lateinit var emptyText: TextView
    private lateinit var adapter: NodeAdapter
    private var nodes: MutableList<ProxyNode> = mutableListOf()
    private val pingResults = mutableMapOf<String, Long>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeManager.applyTheme(this)
        setContentView(R.layout.activity_nodes)

        listView = findViewById(R.id.nodeList)
        statusText = findViewById(R.id.nodesStatus)
        emptyText = findViewById(R.id.nodesEmpty)

        nodes = NodeStore.loadNodes(this)
        adapter = NodeAdapter()
        listView.adapter = adapter
        emptyText.visibility = if (nodes.isEmpty()) View.VISIBLE else View.GONE
        listView.setOnItemClickListener { _, _, position, _ ->
            val node = nodes[position]
            NodeStore.setSelectedId(this, node.id)
            adapter.notifyDataSetChanged()
            finish()
        }
        listView.setOnItemLongClickListener { _, _, position, _ ->
            confirmDeleteNode(nodes[position])
            true
        }
        findViewById<View>(R.id.subsManageBtn).setOnClickListener {
            startActivity(Intent(this, SubscriptionsActivity::class.java))
        }

        if (intent.getBooleanExtra(EXTRA_AUTO_TEST, false) && nodes.isNotEmpty()) {
            runTests(autoSelect = true)
        } else if (nodes.isNotEmpty()) {
            runTests(autoSelect = false)
        }
    }

    override fun onResume() {
        super.onResume()
        // The subscription management screen may have deleted nodes
        // or whole subscriptions while we were in the background.
        nodes = NodeStore.loadNodes(this)
        adapter.notifyDataSetChanged()
        emptyText.visibility = if (nodes.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun confirmDeleteNode(node: ProxyNode) {
        AlertDialog.Builder(this)
            .setTitle(R.string.delete_node_title)
            .setMessage(getString(R.string.delete_node_msg, node.displayName()))
            .setPositiveButton(R.string.delete_confirm) { _, _ ->
                NodeStore.deleteNode(this, node.id)
                pingResults.remove(node.id)
                nodes = NodeStore.loadNodes(this)
                adapter.notifyDataSetChanged()
                emptyText.visibility = if (nodes.isEmpty()) View.VISIBLE else View.GONE
                Toast.makeText(this, R.string.node_deleted, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.import_cancel, null)
            .show()
    }

    private fun runTests(autoSelect: Boolean) {
        statusText.text = getString(R.string.nodes_testing)
        lifecycleScope.launch {
            val results = nodes.map { node ->
                async { node.id to SubscriptionFetcher.tcpPing(node.address, node.port) }
            }.awaitAll()
            for ((id, ms) in results) pingResults[id] = ms
            adapter.notifyDataSetChanged()
            statusText.text = ""
            if (autoSelect) {
                val best = results
                    .filter { it.second >= 0 }
                    .minByOrNull { it.second }
                if (best != null) {
                    NodeStore.setSelectedId(this@NodeListActivity, best.first)
                    adapter.notifyDataSetChanged()
                }
            }
        }
    }

    private inner class NodeAdapter : BaseAdapter() {
        override fun getCount(): Int = nodes.size
        override fun getItem(position: Int): ProxyNode = nodes[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(this@NodeListActivity)
                .inflate(R.layout.item_node, parent, false)
            val node = nodes[position]
            view.findViewById<TextView>(R.id.itemName).text = node.displayName()
            view.findViewById<TextView>(R.id.itemAddress).text = "${node.address}:${node.port}"
            val pingView = view.findViewById<TextView>(R.id.itemPing)
            when (val ms = pingResults[node.id]) {
                null -> pingView.text = ""
                -1L -> {
                    pingView.text = getString(R.string.ping_unreachable)
                    pingView.setTextColor(getColor(R.color.danger))
                }
                else -> {
                    pingView.text = getString(R.string.ping_ms, ms.toInt())
                    pingView.setTextColor(themeColor(R.attr.hsAccentDark))
                }
            }
            val selected = node.id == NodeStore.selectedId(this@NodeListActivity)
            view.findViewById<TextView>(R.id.itemCheck).visibility =
                if (selected) View.VISIBLE else View.GONE
            return view
        }
    }
}
