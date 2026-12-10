package org.freeway.share.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/** Downloads subscription content and measures simple connect latency. */
object SubscriptionFetcher {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun fetch(url: String): String = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Prom/0.2")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
            response.body?.string() ?: throw IllegalStateException("empty body")
        }
    }

    /**
     * Best-effort latency: TCP handshake time to the node server.
     * Returns milliseconds, or -1 when unreachable / not applicable.
     */
    suspend fun tcpPing(address: String, port: Int, timeoutMs: Int = 3000): Long =
        withContext(Dispatchers.IO) {
            val started = System.nanoTime()
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(address, port), timeoutMs)
                }
                (System.nanoTime() - started) / 1_000_000
            } catch (e: Exception) {
                -1L
            }
        }
}
