package org.freeway.share.core

import android.content.Context
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Share self check, run once right after sharing is turned on.
 *
 * The share entry is what friends' phones talk to, and "the entry is
 * listening" is not the same as "friends can actually browse": the
 * request still has to ride the tunnel out through the selected node.
 * This check proves the whole path twice through 127.0.0.1:10809 —
 * once the way the joiner's built-in Wi-Fi proxy settings speak
 * (plain HTTP proxy), once as SOCKS5 — and shows the verdict on the
 * share page, persisted so re-entering the page shows the same result.
 * Every step is written to the connect trace, like the connect
 * self check's marks.
 */
object ShareSelfCheck {

    data class Result(
        val httpOk: Boolean,
        val socksOk: Boolean,
        val detail: String,
        /** ShareManager.sessionStartedAt of the session this result belongs to. */
        val sessionAt: Long,
        val atMillis: Long
    )

    private const val PREFS = "hotshare_share_selfcheck"
    private const val PROBE_HOST = "www.gstatic.com"
    private const val WAIT_FOR_ENTRY_MS = 15_000L
    private const val RETRY_MS = 1_500L

    @Volatile
    var lastResult: Result? = null
        private set

    @Volatile
    var running: Boolean = false
        private set

    private val runningFlag = AtomicBoolean(false)
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: () -> Unit) {
        listeners -= listener
    }

    private fun emit() {
        for (listener in listeners) {
            try {
                listener()
            } catch (e: Exception) {
                // UI listeners must never break the check
            }
        }
    }

    fun runAsync(context: Context) {
        if (!runningFlag.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        val sessionAt = ShareManager.sessionStartedAt
        running = true
        emit()
        Thread {
            try {
                run(appContext, sessionAt)
            } finally {
                runningFlag.set(false)
                running = false
                emit()
            }
        }.start()
    }

    private fun run(context: Context, sessionAt: Long) {
        ConnectTrace.mark(context, "sharecheck:begin")
        // Turning sharing on reloads the core asynchronously; the entry
        // only exists once that reload lands. Retry until the port
        // answers (either probe getting through counts) or time out.
        var http = ProbeOutcome(false, "not tried", answered = false)
        var socks = ProbeOutcome(false, "not tried", answered = false)
        val deadline = System.currentTimeMillis() + WAIT_FOR_ENTRY_MS
        while (true) {
            http = probeHttp()
            socks = probeSocks()
            if (http.answered && socks.answered) break
            if (System.currentTimeMillis() >= deadline) break
            Thread.sleep(RETRY_MS)
        }
        if (!http.answered && !socks.answered) {
            http = ProbeOutcome(false, "entry never came up", answered = false)
            socks = ProbeOutcome(false, "entry never came up", answered = false)
        }
        ConnectTrace.mark(context, "sharecheck:http:${verdict(http)}")
        ConnectTrace.mark(context, "sharecheck:socks:${verdict(socks)}")
        val result = Result(
            httpOk = http.ok,
            socksOk = socks.ok,
            detail = "http: ${http.info}; socks: ${socks.info}",
            sessionAt = sessionAt,
            atMillis = System.currentTimeMillis()
        )
        ConnectTrace.mark(
            context,
            "sharecheck:verdict:http=${result.httpOk},socks=${result.socksOk}"
        )
        lastResult = result
        save(context, result)
        emit()
    }

    private data class ProbeOutcome(val ok: Boolean, val info: String, val answered: Boolean)

    private fun verdict(outcome: ProbeOutcome): String =
        if (outcome.ok) "ok:${outcome.info}" else "fail:${outcome.info}"

    /** One HTTP-proxy request through the entry: GET with absolute URI. */
    private fun probeHttp(): ProbeOutcome {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", ShareManager.SHARE_PORT), 3000)
                socket.soTimeout = 6000
                val request =
                    "GET http://$PROBE_HOST/generate_204 HTTP/1.1\r\n" +
                        "Host: $PROBE_HOST\r\nConnection: close\r\n\r\n"
                socket.getOutputStream().apply {
                    write(request.toByteArray(Charsets.US_ASCII))
                    flush()
                }
                val line = readLine(socket.getInputStream())
                    ?: return ProbeOutcome(false, "no response", answered = true)
                val ok = line.contains(" 204") || line.contains(" 200")
                ProbeOutcome(ok, line.take(60), answered = true)
            }
        } catch (e: Exception) {
            ProbeOutcome(false, describe(e), answered = false)
        }
    }

    /** One SOCKS5 request through the entry: no-auth CONNECT, then GET. */
    private fun probeSocks(): ProbeOutcome {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", ShareManager.SHARE_PORT), 3000)
                socket.soTimeout = 6000
                val out = socket.getOutputStream()
                val input = socket.getInputStream()
                // Greeting: version 5, one method, no-auth.
                out.write(byteArrayOf(0x05, 0x01, 0x00))
                out.flush()
                val greeting = readExactly(input, 2)
                if (greeting[0] != 0x05.toByte() || greeting[1] != 0x00.toByte()) {
                    return ProbeOutcome(false, "greeting rejected", answered = true)
                }
                // CONNECT to PROBE_HOST:80 by domain name.
                val hostBytes = PROBE_HOST.toByteArray(Charsets.US_ASCII)
                val connect = ByteArray(7 + hostBytes.size)
                connect[0] = 0x05
                connect[1] = 0x01
                connect[2] = 0x00
                connect[3] = 0x03
                connect[4] = hostBytes.size.toByte()
                hostBytes.copyInto(connect, 5)
                connect[5 + hostBytes.size] = 0x00
                connect[6 + hostBytes.size] = 0x50
                out.write(connect)
                out.flush()
                val head = readExactly(input, 4)
                if (head[0] != 0x05.toByte() || head[1] != 0x00.toByte()) {
                    return ProbeOutcome(
                        false, "connect refused code ${head[1]}", answered = true
                    )
                }
                // Skip the bound address per its type, plus the port.
                when (head[3].toInt()) {
                    0x01 -> readExactly(input, 4 + 2)
                    0x03 -> {
                        val len = readExactly(input, 1)[0].toInt() and 0xff
                        readExactly(input, len + 2)
                    }
                    0x04 -> readExactly(input, 16 + 2)
                    else -> return ProbeOutcome(false, "bad reply atyp", answered = true)
                }
                val request =
                    "GET /generate_204 HTTP/1.1\r\n" +
                        "Host: $PROBE_HOST\r\nConnection: close\r\n\r\n"
                out.write(request.toByteArray(Charsets.US_ASCII))
                out.flush()
                val line = readLine(input)
                    ?: return ProbeOutcome(false, "no http response", answered = true)
                val ok = line.contains(" 204") || line.contains(" 200")
                ProbeOutcome(ok, line.take(60), answered = true)
            }
        } catch (e: Exception) {
            ProbeOutcome(false, describe(e), answered = false)
        }
    }

    private fun readLine(input: InputStream): String? {
        val buffer = StringBuilder()
        var b: Int
        while (true) {
            b = input.read()
            if (b < 0) break
            if (b == '\n'.code) break
            if (b != '\r'.code) buffer.append(b.toChar())
            if (buffer.length > 200) break
        }
        return if (buffer.isEmpty() && b < 0) null else buffer.toString()
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read < 0) throw IllegalStateException("eof after $offset/$count bytes")
            offset += read
        }
        return buffer
    }

    private fun describe(e: Exception): String =
        "${e.javaClass.simpleName}:${e.message?.take(60) ?: ""}"

    // ------------------------------------------------------------------
    // Persistence: the verdict of the current share session survives
    // process death and page re-entry.
    // ------------------------------------------------------------------

    private fun save(context: Context, result: Result) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("http_ok", result.httpOk)
            .putBoolean("socks_ok", result.socksOk)
            .putString("detail", result.detail)
            .putLong("session_at", result.sessionAt)
            .putLong("at", result.atMillis)
            .apply()
    }

    fun lastSaved(context: Context): Result? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains("session_at")) return null
        return Result(
            httpOk = prefs.getBoolean("http_ok", false),
            socksOk = prefs.getBoolean("socks_ok", false),
            detail = prefs.getString("detail", "") ?: "",
            sessionAt = prefs.getLong("session_at", 0L),
            atMillis = prefs.getLong("at", 0L)
        )
    }

    /** Forget the verdict (sharing stopped; a stale result must not show). */
    fun clear(context: Context) {
        lastResult = null
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        emit()
    }
}
