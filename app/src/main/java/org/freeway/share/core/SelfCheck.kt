package org.freeway.share.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import org.freeway.share.R
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Post-connect self check, run once every time the core comes up.
 *
 * "Connected but no internet" has three very different causes and the
 * user cannot tell them apart; this check can. It probes, in order:
 *   1. the phone's own network (DNS on the physical network),
 *   2. DNS as seen through the tunnel (on the VPN network object),
 *   3. a real HTTPS request through the tunnel (gstatic 204).
 * The first failing step decides the verdict shown in the status area:
 * phone network / tunnel DNS / node-or-path. Every step is written to
 * the connect trace and the verdict is persisted, so the next app
 * launch still shows how the last session's check went.
 */
object SelfCheck {

    enum class Status { RUNNING, OK, UNDERLYING_DNS_FAIL, TUNNEL_DNS_FAIL, NODE_FAIL }

    data class Result(
        val status: Status,
        val summary: String,
        val detail: String,
        val atMillis: Long
    )

    private const val PREFS = "hotshare_selfcheck"
    private const val STEP_TIMEOUT_SECONDS = 9L
    private val executor = Executors.newCachedThreadPool()
    private val running = AtomicBoolean(false)

    fun runAsync(context: Context) {
        if (!running.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        CoreState.selfCheck = Result(
            Status.RUNNING,
            appContext.getString(R.string.status_on_checking),
            "",
            System.currentTimeMillis()
        )
        Thread {
            try {
                run(appContext)
            } finally {
                running.set(false)
            }
        }.start()
    }

    private fun run(context: Context) {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        if (connectivity == null) {
            finish(context, Status.UNDERLYING_DNS_FAIL, "no connectivity service", "")
            return
        }

        // Step 1: the phone's own network must resolve names.
        val underlying = underlyingNetwork(connectivity)
        val step1 = if (underlying == null) {
            StepResult(false, "no underlying network")
        } else {
            timed { underlying.getAllByName("dns.google").firstOrNull()?.hostAddress ?: "" }
        }
        ConnectTrace.mark(context, "selfcheck:underlying-dns:${verdict(step1)}")
        if (!step1.ok) {
            finish(
                context, Status.UNDERLYING_DNS_FAIL,
                context.getString(R.string.selfcheck_underlying_fail),
                "underlying dns: ${step1.info}"
            )
            return
        }

        // Step 2: DNS through the tunnel (resolve on the VPN network).
        val vpn = vpnNetwork(connectivity)
        val step2 = if (vpn == null) {
            StepResult(false, "no vpn network")
        } else {
            timed { vpn.getAllByName("www.gstatic.com").firstOrNull()?.hostAddress ?: "" }
        }
        ConnectTrace.mark(context, "selfcheck:tunnel-dns:${verdict(step2)}")
        if (!step2.ok) {
            finish(
                context, Status.TUNNEL_DNS_FAIL,
                context.getString(R.string.selfcheck_tunnel_dns_fail),
                "underlying dns ok (${step1.info}); tunnel dns: ${step2.info}"
            )
            return
        }

        // Step 3: a real request through the tunnel.
        val step3 = if (vpn == null) {
            StepResult(false, "no vpn network")
        } else {
            timed {
                val connection =
                    vpn.openConnection(URL("https://www.gstatic.com/generate_204")) as HttpURLConnection
                connection.connectTimeout = 8000
                connection.readTimeout = 8000
                connection.instanceFollowRedirects = false
                try {
                    val code = connection.responseCode
                    if (code == 204 || code == 200) "http $code" else throw IllegalStateException("http $code")
                } finally {
                    connection.disconnect()
                }
            }
        }
        ConnectTrace.mark(context, "selfcheck:tunnel-http:${verdict(step3)}")
        if (!step3.ok) {
            finish(
                context, Status.NODE_FAIL,
                context.getString(R.string.selfcheck_node_fail),
                "underlying dns ok (${step1.info}); tunnel dns ok (${step2.info}); http: ${step3.info}"
            )
            return
        }

        finish(
            context, Status.OK,
            context.getString(R.string.selfcheck_ok),
            "underlying dns (${step1.info}); tunnel dns (${step2.info}); ${step3.info}"
        )
    }

    private data class StepResult(val ok: Boolean, val info: String)

    private fun verdict(result: StepResult): String =
        if (result.ok) "ok:${result.info}" else "fail:${result.info}"

    /** Run one probe with a hard timeout; the probe itself is blocking. */
    private fun timed(probe: () -> String): StepResult {
        val started = System.currentTimeMillis()
        return try {
            val value = executor.submit(Callable { probe() })
                .get(STEP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            val elapsed = System.currentTimeMillis() - started
            if (value.isEmpty()) StepResult(false, "empty answer ${elapsed}ms")
            else StepResult(true, "$value ${elapsed}ms")
        } catch (e: TimeoutException) {
            StepResult(false, "timeout ${STEP_TIMEOUT_SECONDS}s")
        } catch (e: Exception) {
            val cause = e.cause ?: e
            StepResult(false, "${cause.javaClass.simpleName}:${cause.message?.take(80)}")
        }
    }

    private fun finish(context: Context, status: Status, summary: String, detail: String) {
        val result = Result(status, summary, detail, System.currentTimeMillis())
        ConnectTrace.mark(context, "selfcheck:verdict:${status.name}")
        CoreState.selfCheck = result
        save(context, result)
    }

    private fun underlyingNetwork(connectivity: ConnectivityManager): Network? {
        DefaultNetworkTracker.network?.let { return it }
        return try {
            connectivity.allNetworks.firstOrNull { network ->
                val caps = connectivity.getNetworkCapabilities(network)
                caps != null &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun vpnNetwork(connectivity: ConnectivityManager): Network? {
        return try {
            connectivity.allNetworks.firstOrNull { network ->
                connectivity.getNetworkCapabilities(network)
                    ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        } catch (e: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------
    // Persistence: last verdict survives process death, shown on the
    // home screen until a newer check replaces it.
    // ------------------------------------------------------------------

    private fun save(context: Context, result: Result) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("status", result.status.name)
            .putString("summary", result.summary)
            .putString("detail", result.detail)
            .putLong("at", result.atMillis)
            .apply()
    }

    fun lastSaved(context: Context): Result? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val status = prefs.getString("status", null) ?: return null
        val summary = prefs.getString("summary", null) ?: return null
        return Result(
            status = try {
                Status.valueOf(status)
            } catch (e: Exception) {
                return null
            },
            summary = summary,
            detail = prefs.getString("detail", "") ?: "",
            atMillis = prefs.getLong("at", 0L)
        )
    }
}
