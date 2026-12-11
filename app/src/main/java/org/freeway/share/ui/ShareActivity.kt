package org.freeway.share.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import com.google.gson.JsonObject
import org.freeway.share.R
import org.freeway.share.core.ThemeManager
import org.freeway.share.core.CoreState
import org.freeway.share.core.HotShareVpnService
import org.freeway.share.core.ShareManager
import org.freeway.share.core.ShareSelfCheck
import org.freeway.share.util.QrUtil

/**
 * "Share with friends": while connected, opens a mixed (HTTP proxy +
 * SOCKS5) entry on the hotspot/LAN, no authentication — friends join
 * either by scanning the code (HotShare on their side) or by typing
 * the hotspot gateway address + port into their phone's built-in
 * Wi-Fi proxy settings, which speak HTTP proxy and have no credential
 * fields. The address shown is frozen when sharing starts; it never
 * changes while the session lasts.
 */
class ShareActivity : AppCompatActivity() {

    private lateinit var shareSwitch: SwitchCompat
    private lateinit var hotspotBanner: View
    private lateinit var needConnect: TextView
    private lateinit var details: View
    private lateinit var qrView: ImageView
    private lateinit var fieldsCard: View
    private lateinit var noHotspot: TextView
    private lateinit var hostView: TextView
    private lateinit var portView: TextView
    private lateinit var selfCheckView: TextView

    private val stateListener: () -> Unit = { runOnUiThread { render() } }
    private val checkListener: () -> Unit = { runOnUiThread { render() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeManager.applyTheme(this)
        setContentView(R.layout.activity_share)

        shareSwitch = findViewById(R.id.shareSwitch)
        hotspotBanner = findViewById(R.id.shareHotspotBanner)
        needConnect = findViewById(R.id.shareNeedConnect)
        details = findViewById(R.id.shareDetails)
        qrView = findViewById(R.id.shareQr)
        fieldsCard = findViewById(R.id.shareFieldsCard)
        noHotspot = findViewById(R.id.shareNoHotspot)
        hostView = findViewById(R.id.shareHost)
        portView = findViewById(R.id.sharePort)
        selfCheckView = findViewById(R.id.shareSelfCheck)

        shareSwitch.setOnCheckedChangeListener { _, checked ->
            if (checked == ShareManager.enabled) return@setOnCheckedChangeListener
            if (checked) {
                if (!CoreState.isOn) {
                    shareSwitch.isChecked = false
                    Toast.makeText(this, R.string.share_need_connect, Toast.LENGTH_SHORT).show()
                    return@setOnCheckedChangeListener
                }
                if (ShareManager.detectHotspotAddress(this) == null) {
                    // No hotspot, no share: friends connect THROUGH the
                    // hotspot, so presenting a code/address now would
                    // send them to a dead end. Block and say so plainly.
                    shareSwitch.isChecked = false
                    showHotspotDialog()
                    render()
                    return@setOnCheckedChangeListener
                }
                // Freezes the hotspot gateway address for this session.
                ShareManager.start(this)
            } else {
                ShareManager.stop(this)
                ShareSelfCheck.clear(this)
            }
            // Rebuild the running core so the entry appears/disappears now.
            if (CoreState.isOn) HotShareVpnService.rebuild(this)
            if (checked) ShareSelfCheck.runAsync(this)
            render()
        }

        listOf(hostView, portView).forEach { field ->
            field.setOnClickListener {
                copyText(field.text.toString())
            }
        }

        CoreState.addListener(stateListener)
        ShareSelfCheck.addListener(checkListener)
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onDestroy() {
        CoreState.removeListener(stateListener)
        ShareSelfCheck.removeListener(checkListener)
        super.onDestroy()
    }

    private fun render() {
        // Live hotspot check on every render (page entry, resume,
        // state changes): no AP interface up -> the banner stays on
        // top of the page until the hotspot is actually open.
        hotspotBanner.visibility =
            if (ShareManager.detectHotspotAddress(this) == null) View.VISIBLE else View.GONE
        shareSwitch.isChecked = ShareManager.enabled
        val showDetails = ShareManager.enabled && CoreState.isOn
        needConnect.visibility =
            if (ShareManager.enabled && !CoreState.isOn) View.VISIBLE else View.GONE
        details.visibility = if (showDetails) View.VISIBLE else View.GONE
        if (!showDetails) return

        // The address is the one frozen when sharing was turned on;
        // re-entering this page must never show a different one.
        val host = ShareManager.sessionHost
        if (host == null) {
            // No AP interface was up when sharing started.
            noHotspot.visibility = View.VISIBLE
            qrView.visibility = View.GONE
            fieldsCard.visibility = View.GONE
            selfCheckView.visibility = View.GONE
            return
        }
        noHotspot.visibility = View.GONE
        qrView.visibility = View.VISIBLE
        fieldsCard.visibility = View.VISIBLE
        hostView.text = host
        portView.text = ShareManager.SHARE_PORT.toString()
        qrView.setImageBitmap(QrUtil.encode(sharePayload(host)))
        renderSelfCheck()
    }

    private fun renderSelfCheck() {
        val result = sessionCheckResult()
        when {
            ShareSelfCheck.running -> {
                selfCheckView.visibility = View.VISIBLE
                selfCheckView.setText(R.string.share_check_running)
            }
            result != null -> {
                selfCheckView.visibility = View.VISIBLE
                selfCheckView.text = buildString {
                    append(getString(R.string.share_check_label))
                    append("：HTTP ")
                    append(getString(if (result.httpOk) R.string.share_check_ok else R.string.share_check_fail))
                    append(" · SOCKS ")
                    append(getString(if (result.socksOk) R.string.share_check_ok else R.string.share_check_fail))
                }
            }
            else -> {
                // Sharing is on but this session has no verdict yet
                // (e.g. the process was restarted mid-session): run it.
                selfCheckView.visibility = View.VISIBLE
                selfCheckView.setText(R.string.share_check_running)
                ShareSelfCheck.runAsync(this)
            }
        }
    }

    /** The self check verdict belonging to the current share session, if any. */
    private fun sessionCheckResult(): ShareSelfCheck.Result? {
        val sessionAt = ShareManager.sessionStartedAt
        if (sessionAt == 0L) return null
        ShareSelfCheck.lastResult?.let { if (it.sessionAt == sessionAt) return it }
        return ShareSelfCheck.lastSaved(this)?.takeIf { it.sessionAt == sessionAt }
    }

    /**
     * Everything a friend's HotShare needs to join, in one QR code:
     * the frozen gateway address, the port, and a display name.
     * No Wi-Fi credentials — joining the hotspot itself is done in
     * the system Wi-Fi list, before the friend ever opens HotShare.
     */
    private fun sharePayload(host: String): String {
        val json = JsonObject()
        json.addProperty("app", "Prom")
        json.addProperty("v", 3)
        json.addProperty("host", host)
        json.addProperty("port", ShareManager.SHARE_PORT)
        json.addProperty("name", deviceNickname())
        return json.toString()
    }

    private fun deviceNickname(): String {
        val name = try {
            Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME)
        } catch (e: Exception) {
            null
        }
        return if (!name.isNullOrBlank()) name else (Build.MODEL ?: getString(R.string.join_default_name))
    }

    /** Blocking prompt shown when sharing is attempted with no hotspot up. */
    private fun showHotspotDialog() {
        AlertDialog.Builder(this)
            .setMessage(R.string.share_hotspot_banner)
            .setPositiveButton(R.string.share_hotspot_go) { _, _ -> openHotspotSettings() }
            .setNegativeButton(R.string.import_got_it, null)
            .show()
    }

    private fun openHotspotSettings() {
        // The tethering settings action is not a public constant on
        // older APIs; try it by name, fall back to the settings home.
        try {
            startActivity(Intent("android.settings.TETHER_SETTINGS"))
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (e2: Exception) {
                // No settings entry reachable; the banner text still
                // tells the user exactly where to go.
            }
        }
    }

    private fun copyText(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Prom", text))
        Toast.makeText(this, R.string.share_copied, Toast.LENGTH_SHORT).show()
    }
}
