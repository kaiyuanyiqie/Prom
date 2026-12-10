package org.freeway.share.core

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Breadcrumb trail for the connect path.
 *
 * The VPN service runs the sing-box core in-process; if the core dies
 * at the native layer (Go panic / SIGABRT) no Java exception ever
 * reaches CrashGuard and the app simply vanishes. To keep such a
 * death diagnosable, every key step of a connect attempt appends one
 * timestamped line to a file on disk (flushed + fsynced, so the line
 * survives the process being killed). A connect session starts with
 * "connect-begin" and is finished by one of "core-on", "failed:" or
 * "core-off". On the next launch, if the last session never finished,
 * [unfinishedSession] returns its lines so the UI can show exactly
 * which step the process died on.
 */
object ConnectTrace {
    private const val FILE_NAME = "connect_trace.log"
    private const val MAX_BYTES = 64 * 1024L
    private val lock = Any()
    private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    fun mark(context: Context, step: String) {
        try {
            val file = File(context.applicationContext.filesDir, FILE_NAME)
            synchronized(lock) {
                FileOutputStream(file, true).use { out ->
                    val line = "${timeFormat.format(Date())} $step\n"
                    out.write(line.toByteArray(Charsets.UTF_8))
                    out.flush()
                    try {
                        out.fd.sync()
                    } catch (ignored: Exception) {
                        // fsync is best effort
                    }
                }
                trimLocked(file)
            }
        } catch (ignored: Throwable) {
            // breadcrumbs must never break the connect path itself
        }
    }

    private fun trimLocked(file: File) {
        try {
            if (file.length() <= MAX_BYTES) return
            val text = file.readText()
            val tail = text.takeLast((MAX_BYTES / 2).toInt())
            val start = tail.indexOf('\n')
            file.writeText(if (start >= 0) tail.substring(start + 1) else tail)
        } catch (ignored: Exception) {
            // trimming is best effort
        }
    }

    /**
     * Lines of the last connect session if it never reached a finish
     * marker, or null when the last session completed (or none ran).
     */
    fun unfinishedSession(context: Context): String? {
        val file = File(context.applicationContext.filesDir, FILE_NAME)
        if (!file.exists()) return null
        val lines = try {
            file.readLines()
        } catch (e: Exception) {
            return null
        }
        val begin = lines.indexOfLast { it.contains("connect-begin") }
        if (begin < 0) return null
        val session = lines.subList(begin, lines.size)
        val finished = session.any {
            it.contains("core-on") || it.contains("failed:") || it.contains("core-off")
        }
        if (finished) return null
        return session.joinToString("\n")
    }

    fun clear(context: Context) {
        try {
            File(context.applicationContext.filesDir, FILE_NAME).delete()
        } catch (ignored: Exception) {
        }
    }
}
