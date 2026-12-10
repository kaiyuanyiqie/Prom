package org.freeway.share.ui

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
import kotlinx.coroutines.launch
import org.freeway.share.R
import org.freeway.share.core.ThemeManager
import org.freeway.share.data.NodeStore
import org.freeway.share.data.Subscription

/**
 * Subscription management: every imported subscription with a refresh
 * and a delete of its own, plus a wipe-everything entry. Deleting a
 * subscription also deletes the nodes that came from it.
 */
class SubscriptionsActivity : AppCompatActivity() {

    private lateinit var listView: ListView
    private lateinit var emptyText: TextView
    private lateinit var clearBtn: TextView
    private lateinit var adapter: SubAdapter
    private var subs: MutableList<Subscription> = mutableListOf()
    private val refreshing = mutableSetOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeManager.applyTheme(this)
        setContentView(R.layout.activity_subscriptions)

        listView = findViewById(R.id.subList)
        emptyText = findViewById(R.id.subsEmpty)
        clearBtn = findViewById(R.id.subsClearBtn)
        adapter = SubAdapter()
        listView.adapter = adapter
        clearBtn.setOnClickListener { confirmClearAll() }
        reload()
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun reload() {
        subs = NodeStore.loadSubscriptions(this)
        adapter.notifyDataSetChanged()
        emptyText.visibility = if (subs.isEmpty()) View.VISIBLE else View.GONE
        clearBtn.visibility = if (subs.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun confirmDelete(sub: Subscription) {
        AlertDialog.Builder(this)
            .setTitle(R.string.subs_delete_title)
            .setMessage(R.string.subs_delete_msg)
            .setPositiveButton(R.string.delete_confirm) { _, _ ->
                NodeStore.removeSubscription(this, sub.url)
                reload()
            }
            .setNegativeButton(R.string.import_cancel, null)
            .show()
    }

    private fun confirmClearAll() {
        AlertDialog.Builder(this)
            .setTitle(R.string.subs_clear_title)
            .setMessage(R.string.subs_clear_msg)
            .setPositiveButton(R.string.delete_confirm) { _, _ ->
                NodeStore.clearAll(this)
                reload()
            }
            .setNegativeButton(R.string.import_cancel, null)
            .show()
    }

    private fun refresh(sub: Subscription) {
        if (!refreshing.add(sub.url)) return
        adapter.notifyDataSetChanged()
        lifecycleScope.launch {
            try {
                val count = ImportHelper.refreshSubscription(this@SubscriptionsActivity, sub.url)
                Toast.makeText(
                    this@SubscriptionsActivity,
                    getString(R.string.subs_refreshed, count),
                    Toast.LENGTH_SHORT
                ).show()
            } catch (e: Exception) {
                Toast.makeText(
                    this@SubscriptionsActivity,
                    R.string.subs_refresh_failed,
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                refreshing.remove(sub.url)
                reload()
            }
        }
    }

    private inner class SubAdapter : BaseAdapter() {
        override fun getCount(): Int = subs.size
        override fun getItem(position: Int): Subscription = subs[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(this@SubscriptionsActivity)
                .inflate(R.layout.item_subscription, parent, false)
            val sub = subs[position]
            view.findViewById<TextView>(R.id.subTitle).text = sub.displayTitle()
            view.findViewById<TextView>(R.id.subUrl).text = sub.url
            val count = NodeStore.loadNodes(this@SubscriptionsActivity)
                .count { it.source == sub.url }
            view.findViewById<TextView>(R.id.subCount).text =
                getString(R.string.subs_count, count)
            val refreshBtn = view.findViewById<TextView>(R.id.subRefreshBtn)
            refreshBtn.text = getString(
                if (sub.url in refreshing) R.string.subs_refreshing else R.string.subs_refresh
            )
            refreshBtn.setOnClickListener { refresh(sub) }
            view.findViewById<TextView>(R.id.subDeleteBtn).setOnClickListener {
                confirmDelete(sub)
            }
            return view
        }
    }
}
