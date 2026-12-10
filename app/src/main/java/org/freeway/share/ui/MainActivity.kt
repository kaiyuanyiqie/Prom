package org.freeway.share.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Paint
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.freeway.share.R
import org.freeway.share.core.ConnectTrace
import org.freeway.share.core.CoreState
import org.freeway.share.core.JoinManager
import org.freeway.share.core.SelfCheck
import org.freeway.share.core.CrashGuard
import org.freeway.share.core.HotShareVpnService
import org.freeway.share.core.RemoteConfig
import org.freeway.share.core.ThemeManager
import org.freeway.share.core.themeColor
import org.freeway.share.data.NodeStore

class MainActivity : AppCompatActivity() {

    private lateinit var nodeName: TextView
    private lateinit var nodeHint: TextView
    private lateinit var nodeChange: TextView
    private lateinit var connectBtn: TextView
    private lateinit var statusText: TextView
    private lateinit var stabilityHint: TextView
    private lateinit var noticeCard: View
    private lateinit var noticeTitle: TextView
    private lateinit var noticeBody: TextView
    private lateinit var noticeButton: TextView
    private lateinit var joinStatusCard: View
    private lateinit var joinStatusText: TextView

    private val stateListener: () -> Unit = { runOnUiThread { render() } }

    private val vpnPrepareLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            HotShareVpnService.start(this)
        }
    }

    private val scanLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val text = result.data?.getStringExtra(ScanActivity.EXTRA_RESULT)
        if (result.resultCode == Activity.RESULT_OK && !text.isNullOrBlank()) {
            runImport(text, single = false)
        }
    }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            scanLauncher.launch(Intent(this, ScanActivity::class.java))
        } else {
            Toast.makeText(this, R.string.scan_no_camera, Toast.LENGTH_LONG).show()
        }
    }

    // --- Join a friend's share: scan -> VPN (hotspot already joined) ---

    private val joinScanLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val text = result.data?.getStringExtra(ScanActivity.EXTRA_RESULT)
        if (result.resultCode == Activity.RESULT_OK && !text.isNullOrBlank()) {
            onJoinScanned(text)
        }
    }

    private val joinCameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            joinScanLauncher.launch(joinScanIntent())
        } else {
            Toast.makeText(this, R.string.scan_no_camera, Toast.LENGTH_LONG).show()
        }
    }

    /** Scan intent for joining: the scan page shows the join hotspot hint. */
    private fun joinScanIntent(): Intent =
        Intent(this, ScanActivity::class.java)
            .putExtra(ScanActivity.EXTRA_JOIN_MODE, true)

    private val joinVpnPrepareLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            HotShareVpnService.start(this)
        } else {
            JoinManager.disconnect(this)
            Toast.makeText(this, R.string.connect_failed, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeManager.applyTheme(this)
        setContentView(R.layout.activity_main)

        nodeName = findViewById(R.id.nodeName)
        nodeHint = findViewById(R.id.nodeHint)
        nodeChange = findViewById(R.id.nodeChange)
        connectBtn = findViewById(R.id.connectBtn)
        statusText = findViewById(R.id.statusText)
        stabilityHint = findViewById(R.id.stabilityHint)
        noticeCard = findViewById(R.id.noticeCard)
        noticeTitle = findViewById(R.id.noticeTitle)
        noticeBody = findViewById(R.id.noticeBody)
        noticeButton = findViewById(R.id.noticeButton)
        joinStatusCard = findViewById(R.id.joinStatusCard)
        joinStatusText = findViewById(R.id.joinStatusText)

        findViewById<View>(R.id.importBtn).setOnClickListener { showImportChoices() }
        findViewById<View>(R.id.nodeCard).setOnClickListener {
            // State-aware: with an empty list the button is the way
            // INTO importing; with nodes it opens the list to switch.
            if (NodeStore.loadNodes(this).isEmpty()) {
                showImportChoices()
            } else {
                startActivity(Intent(this, NodeListActivity::class.java))
            }
        }
        connectBtn.setOnClickListener { toggleConnection() }
        findViewById<View>(R.id.shareCard).setOnClickListener {
            startActivity(Intent(this, ShareActivity::class.java))
        }
        findViewById<View>(R.id.joinCard).setOnClickListener { startJoinScan() }
        findViewById<View>(R.id.joinDisconnectBtn).setOnClickListener {
            JoinManager.disconnect(this)
        }
        val aboutLink = findViewById<TextView>(R.id.aboutLink)
        aboutLink.paintFlags = aboutLink.paintFlags or Paint.UNDERLINE_TEXT_FLAG
        aboutLink.setOnClickListener {
            startActivity(Intent(this, AboutActivity::class.java))
        }
        CoreState.addListener(stateListener)
        JoinManager.addListener(stateListener)
        render()
        maybeShowCrashTrace()
    }

    /** If the previous launch crashed, show the recorded trace once. */
    private fun maybeShowCrashTrace() {
        val javaTrace = try {
            CrashGuard.consumeTrace(this)
        } catch (e: Exception) {
            null
        }
        // A native-layer death (Go panic) leaves no Java trace; the
        // connect breadcrumb trail + core crash log cover that case.
        val connectReport = try {
            CrashGuard.consumeConnectReport(this)
        } catch (e: Exception) {
            null
        }
        val trace = listOfNotNull(javaTrace, connectReport)
            .joinToString("\n\n")
            .ifBlank { null } ?: return
        val body = TextView(this).apply {
            text = trace
            textSize = 11f
            setPadding(48, 16, 48, 0)
            setTextIsSelectable(true)
        }
        val scroll = android.widget.ScrollView(this).apply { addView(body) }
        AlertDialog.Builder(this)
            .setTitle(R.string.crash_last_title)
            .setMessage(R.string.crash_last_body)
            .setView(scroll)
            .setPositiveButton(R.string.import_got_it, null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onDestroy() {
        CoreState.removeListener(stateListener)
        JoinManager.removeListener(stateListener)
        super.onDestroy()
    }

    private fun toggleConnection() {
        if (CoreState.isBusy) return
        if (CoreState.isOn) {
            // Disconnecting a join session also forgets its target,
            // not just stops the core.
            if (JoinManager.active) {
                JoinManager.disconnect(this)
            } else {
                HotShareVpnService.stop(this)
            }
            return
        }
        if (JoinManager.active) {
            // Join session exists but the core is down: retry its VPN.
            startJoinVpn()
            return
        }
        if (NodeStore.selectedNode(this) == null) {
            Toast.makeText(this, R.string.connect_need_node, Toast.LENGTH_SHORT).show()
            showImportChoices()
            return
        }
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            vpnPrepareLauncher.launch(prepareIntent)
        } else {
            HotShareVpnService.start(this)
        }
    }

    private fun showImportChoices() {
        val items = arrayOf(
            getString(R.string.import_sub),
            getString(R.string.import_single),
            getString(R.string.import_scan),
            getString(R.string.subs_title)
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.import_title)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showPasteDialog(single = false)
                    1 -> showPasteDialog(single = true)
                    2 -> startScan()
                    else -> startActivity(Intent(this, SubscriptionsActivity::class.java))
                }
            }
            .show()
    }

    private fun showPasteDialog(single: Boolean) {
        val input = EditText(this).apply {
            hint = getString(if (single) R.string.import_single_hint else R.string.import_sub_hint)
            setSingleLine(false)
            minLines = 2
        }
        val padding = (20 * resources.displayMetrics.density).toInt()
        val container = android.widget.FrameLayout(this).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(if (single) R.string.import_single else R.string.import_sub)
            .setView(container)
            .setPositiveButton(R.string.import_ok) { _, _ ->
                val text = input.text.toString()
                if (text.isBlank()) {
                    Toast.makeText(this, R.string.import_empty, Toast.LENGTH_SHORT).show()
                } else {
                    runImport(text, single)
                }
            }
            .setNegativeButton(R.string.import_cancel, null)
            .show()
    }

    /** Non-cancelable progress shown for the whole import, start to finish. */
    private fun showImportingDialog(): AlertDialog {
        val padding = (24 * resources.displayMetrics.density).toInt()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(padding, padding / 2, padding, padding / 2)
            addView(ProgressBar(this@MainActivity))
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.importing)
                textSize = 16f
                setPadding(padding / 2, 0, 0, 0)
            })
        }
        return AlertDialog.Builder(this)
            .setView(row)
            .setCancelable(false)
            .show()
    }

    private fun showImportFailed(single: Boolean) {
        AlertDialog.Builder(this)
            .setTitle(R.string.import_failed_title)
            .setMessage(if (single) R.string.import_failed_single else R.string.import_failed_sub)
            .setPositiveButton(R.string.import_got_it, null)
            .show()
    }

    /**
     * Every import runs with a visible loading state from the first tap:
     * progress dialog up front, node list on success, a clear failure
     * dialog otherwise — never a silent, unresponsive screen.
     */
    private fun runImport(text: String, single: Boolean) {
        val progress = showImportingDialog()
        lifecycleScope.launch {
            try {
                if (single) {
                    ImportHelper.importSingleNode(this@MainActivity, text)
                } else {
                    ImportHelper.importFromText(this@MainActivity, text)
                }
                progress.dismiss()
                ImportHelper.openNodeListAfterImport(this@MainActivity)
            } catch (e: Exception) {
                progress.dismiss()
                showImportFailed(single)
            }
        }
    }

    private fun startScan() {
        val granted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            scanLauncher.launch(Intent(this, ScanActivity::class.java))
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // ------------------------------------------------------------------
    // Join a friend's share
    // ------------------------------------------------------------------

    private fun startJoinScan() {
        if (JoinManager.active) {
            Toast.makeText(this, R.string.join_busy_disconnect_first, Toast.LENGTH_SHORT).show()
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            joinScanLauncher.launch(joinScanIntent())
        } else {
            joinCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun onJoinScanned(text: String) {
        val target = JoinManager.parseQr(text)
        if (target == null) {
            Toast.makeText(this, R.string.join_bad_code, Toast.LENGTH_LONG).show()
            return
        }
        if (CoreState.isOn || CoreState.isBusy) {
            Toast.makeText(this, R.string.join_busy_disconnect_first, Toast.LENGTH_LONG).show()
            return
        }
        // Pre-flight reachability check BEFORE any tunnel starts.
        // Scanning the code proves nothing about being on the
        // sharer's hotspot — and without the hotspot there is no
        // path to the share entry at all (Android will not let an
        // app switch Wi-Fi silently, so the app must detect this
        // and say so). If the entry answers, proceed exactly as
        // before; the post-connect self-check hint stays as the
        // fallback for anything this probe cannot see.
        val checking = showJoinCheckingDialog()
        lifecycleScope.launch {
            val reachable = withContext(Dispatchers.IO) {
                JoinManager.probeReachable(target)
            }
            checking.dismiss()
            if (!reachable) {
                ConnectTrace.mark(
                    this@MainActivity,
                    "join:precheck:fail:${target.host}:${target.port}"
                )
                AlertDialog.Builder(this@MainActivity)
                    .setMessage(R.string.join_unreachable)
                    .setPositiveButton(R.string.import_got_it, null)
                    .show()
                return@launch
            }
            ConnectTrace.mark(
                this@MainActivity,
                "join:precheck:ok:${target.host}:${target.port}"
            )
            JoinManager.begin(this@MainActivity, target)
            startJoinVpn()
        }
    }

    /** Non-cancelable progress shown while the join pre-check runs. */
    private fun showJoinCheckingDialog(): AlertDialog {
        val padding = (24 * resources.displayMetrics.density).toInt()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(padding, padding / 2, padding, padding / 2)
            addView(ProgressBar(this@MainActivity))
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.join_precheck_running)
                textSize = 16f
                setPadding(padding / 2, 0, 0, 0)
            })
        }
        return AlertDialog.Builder(this)
            .setView(row)
            .setCancelable(false)
            .show()
    }

    private fun startJoinVpn() {
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            joinVpnPrepareLauncher.launch(prepareIntent)
        } else {
            HotShareVpnService.start(this)
        }
    }

    private fun renderJoin() {
        val target = JoinManager.target
        if (target == null) {
            joinStatusCard.visibility = View.GONE
            return
        }
        joinStatusCard.visibility = View.VISIBLE
        val name = target.name.ifBlank { getString(R.string.join_default_name) }
        joinStatusText.text = if (CoreState.isOn) {
            getString(R.string.join_joined, name)
        } else {
            getString(R.string.join_starting, name)
        }
    }

    private fun render() {
        // The node button follows the LIST, not the selection: empty
        // list -> 「导入节点」 (opens the import menu), any nodes ->
        // 「更换节点」 (opens the node list). No dead-end states.
        val hasNodes = NodeStore.loadNodes(this).isNotEmpty()
        val node = NodeStore.selectedNode(this)
        if (!hasNodes) {
            nodeName.text = getString(R.string.node_none_title)
            nodeHint.text = getString(R.string.node_none_hint)
            nodeChange.text = getString(R.string.btn_import_nodes)
        } else if (node == null) {
            nodeName.text = getString(R.string.node_select_title)
            nodeHint.text = getString(R.string.node_select_hint)
            nodeChange.text = getString(R.string.btn_change_nodes)
        } else {
            nodeName.text = node.displayName()
            nodeHint.text = "${node.address}:${node.port}"
            nodeChange.text = getString(R.string.btn_change_nodes)
        }
        stabilityHint.visibility =
            if (CoreState.phase == CoreState.Phase.ON) View.VISIBLE else View.GONE
        when (CoreState.phase) {
            CoreState.Phase.ON -> {
                connectBtn.text = getString(R.string.disconnect)
                connectBtn.setBackgroundResource(R.drawable.bg_connect_circle)
                connectBtn.setTextColor(ContextCompat.getColor(this, R.color.white))
                val check = CoreState.selfCheck
                statusText.text = when {
                    check == null -> getString(R.string.status_on)
                    check.status == SelfCheck.Status.RUNNING ->
                        getString(R.string.status_on_checking)
                    // A failed check inside a join session almost
                    // always means the phone never got onto the
                    // friend's hotspot — say exactly that, not the
                    // technical verdict.
                    JoinManager.active && check.status != SelfCheck.Status.OK ->
                        getString(R.string.join_check_fail_hint)
                    else -> check.summary
                }
            }
            CoreState.Phase.STARTING -> {
                connectBtn.text = "…"
                connectBtn.setBackgroundResource(R.drawable.bg_connect_circle)
                connectBtn.setTextColor(ContextCompat.getColor(this, R.color.white))
                statusText.text = getString(R.string.status_connecting)
            }
            CoreState.Phase.STOPPING -> {
                connectBtn.text = "…"
                connectBtn.setBackgroundResource(R.drawable.bg_connect_circle_off)
                connectBtn.setTextColor(themeColor(R.attr.hsAccentDark))
                statusText.text = getString(R.string.status_stopping)
            }
            CoreState.Phase.OFF -> {
                connectBtn.text = getString(R.string.connect)
                connectBtn.setBackgroundResource(R.drawable.bg_connect_circle_off)
                connectBtn.setTextColor(themeColor(R.attr.hsAccentDark))
                val saved = SelfCheck.lastSaved(this)
                statusText.text = CoreState.lastError
                    ?: saved?.takeIf {
                        it.status != SelfCheck.Status.OK && it.status != SelfCheck.Status.RUNNING
                    }?.let { getString(R.string.last_selfcheck_prefix) + it.summary }
                    ?: getString(R.string.status_off)
            }
        }
        renderJoin()
        renderNotice()
    }

    private fun renderNotice() {
        val notice = RemoteConfig.notice
        if (notice == null) {
            noticeCard.visibility = View.GONE
            return
        }
        noticeCard.visibility = View.VISIBLE
        noticeTitle.text = notice.title
        noticeBody.text = notice.body
        noticeTitle.visibility = if (notice.title.isEmpty()) View.GONE else View.VISIBLE
        noticeBody.visibility = if (notice.body.isEmpty()) View.GONE else View.VISIBLE
        if (notice.buttonText.isNotEmpty() && notice.buttonUrl.isNotEmpty()) {
            noticeButton.visibility = View.VISIBLE
            noticeButton.text = notice.buttonText
            noticeButton.setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(notice.buttonUrl)))
                } catch (e: Exception) {
                    // a bad link in remote config must never disturb the user
                }
            }
        } else {
            noticeButton.visibility = View.GONE
        }
    }
}
