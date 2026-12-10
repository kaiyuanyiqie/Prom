package org.freeway.share.core

import android.net.ConnectivityManager
import android.net.DnsResolver
import android.net.Network
import android.os.Build
import android.os.CancellationSignal
import android.system.ErrnoException
import androidx.annotation.RequiresApi
import io.nekohasekai.libbox.ExchangeContext
import io.nekohasekai.libbox.LocalDNSTransport
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Tracks the system's current default network for DNS lookups. */
object DefaultNetworkTracker {
    @Volatile
    var network: Network? = null
}

/**
 * Platform DNS transport for the core's "local" DNS server, backed by
 * Android's DnsResolver on the current default network. This mirrors
 * what the official sing-box Android client does: without a platform
 * transport, libbox falls back to a Go resolver that cannot reach the
 * Android system DNS, so name resolution inside the tunnel is broken.
 *
 * The libbox side calls these methods synchronously from Go threads,
 * so each call blocks on a latch until the async DnsResolver callback
 * (or a cancellation from the core) completes it.
 */
class LocalDnsTransport(
    private val connectivity: ConnectivityManager
) : LocalDNSTransport {

    private val executor = Executors.newCachedThreadPool()

    override fun raw(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    private fun defaultNetwork(): Network {
        DefaultNetworkTracker.network?.let { return it }
        // Fallback: never resolve on the VPN network itself (that is
        // what ConnectivityManager.activeNetwork returns while the
        // tunnel is up) — queries issued there loop back into the
        // tunnel and time out. Scan for a physical network instead.
        val networks = try {
            connectivity.allNetworks ?: emptyArray()
        } catch (e: Exception) {
            emptyArray()
        }
        for (network in networks) {
            val caps = try {
                connectivity.getNetworkCapabilities(network)
            } catch (e: Exception) {
                null
            } ?: continue
            if (!caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) &&
                caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            ) {
                return network
            }
        }
        val active = connectivity.activeNetwork
        if (active != null) {
            val caps = try {
                connectivity.getNetworkCapabilities(active)
            } catch (e: Exception) {
                null
            }
            if (caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) != true) {
                return active
            }
        }
        throw IllegalStateException("missing default interface")
    }

    override fun exchange(ctx: ExchangeContext, message: ByteArray) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw UnsupportedOperationException("raw DNS exchange needs Android 10+")
        }
        exchangeRaw(ctx, message)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun exchangeRaw(ctx: ExchangeContext, message: ByteArray) {
        val network = defaultNetwork()
        val latch = CountDownLatch(1)
        val done = AtomicBoolean(false)
        val signal = CancellationSignal()
        var failure: Throwable? = null
        ctx.onCancel {
            if (done.compareAndSet(false, true)) {
                failure = CancellationException()
                try {
                    signal.cancel()
                } catch (ignored: Throwable) {
                }
                latch.countDown()
            }
        }
        val callback = object : DnsResolver.Callback<ByteArray> {
            override fun onAnswer(answer: ByteArray, rcode: Int) {
                if (done.compareAndSet(false, true)) {
                    if (rcode == 0) ctx.rawSuccess(answer) else ctx.errorCode(rcode)
                    latch.countDown()
                }
            }

            override fun onError(error: DnsResolver.DnsException) {
                if (done.compareAndSet(false, true)) {
                    val cause = error.cause
                    if (cause is ErrnoException) {
                        ctx.errnoCode(cause.errno)
                    } else {
                        failure = error
                    }
                    latch.countDown()
                }
            }
        }
        DnsResolver.getInstance().rawQuery(
            network, message, DnsResolver.FLAG_NO_RETRY, executor, signal, callback
        )
        latch.await()
        failure?.let { throw it }
    }

    override fun lookup(ctx: ExchangeContext, network: String, domain: String) {
        val net = defaultNetwork()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            lookupAsync(ctx, net, network, domain)
        } else {
            val answer = try {
                net.getAllByName(domain)
            } catch (e: UnknownHostException) {
                ctx.errorCode(RCODE_NXDOMAIN)
                return
            }
            ctx.success(answer.mapNotNull { it.hostAddress }.joinToString("\n"))
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun lookupAsync(ctx: ExchangeContext, net: Network, network: String, domain: String) {
        val latch = CountDownLatch(1)
        val done = AtomicBoolean(false)
        val signal = CancellationSignal()
        var failure: Throwable? = null
        ctx.onCancel {
            if (done.compareAndSet(false, true)) {
                failure = CancellationException()
                try {
                    signal.cancel()
                } catch (ignored: Throwable) {
                }
                latch.countDown()
            }
        }
        val callback = object : DnsResolver.Callback<Collection<InetAddress>> {
            override fun onAnswer(answer: Collection<InetAddress>, rcode: Int) {
                if (done.compareAndSet(false, true)) {
                    if (rcode == 0) {
                        ctx.success(answer.mapNotNull { it.hostAddress }.joinToString("\n"))
                    } else {
                        ctx.errorCode(rcode)
                    }
                    latch.countDown()
                }
            }

            override fun onError(error: DnsResolver.DnsException) {
                if (done.compareAndSet(false, true)) {
                    val cause = error.cause
                    if (cause is ErrnoException) {
                        ctx.errnoCode(cause.errno)
                    } else {
                        failure = error
                    }
                    latch.countDown()
                }
            }
        }
        val type = when {
            network.endsWith("4") -> DnsResolver.TYPE_A
            network.endsWith("6") -> DnsResolver.TYPE_AAAA
            else -> null
        }
        if (type != null) {
            DnsResolver.getInstance().query(
                net, domain, type, DnsResolver.FLAG_NO_RETRY, executor, signal, callback
            )
        } else {
            DnsResolver.getInstance().query(
                net, domain, DnsResolver.FLAG_NO_RETRY, executor, signal, callback
            )
        }
        latch.await()
        failure?.let { throw it }
    }

    companion object {
        private const val RCODE_NXDOMAIN = 3
    }
}
