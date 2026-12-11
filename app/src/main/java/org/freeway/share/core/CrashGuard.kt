package org.freeway.share.core

import android.content.Context
import org.freeway.share.R
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Last-resort crash recorder: installs a default uncaught-exception
 * handler that saves the stack trace to a file before chaining to the
 * previous handler (so the system's crash behaviour is unchanged).
 * The main screen reads the trace back once on the next launch and
 * shows it, which turns any future "it just crashes" report into a
 * readable stack trace.
 */
object CrashGuard {
    private const val FILE_NAME = "last_crash.txt"
    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        val file = File(context.filesDir, FILE_NAME)
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                file.writeText(sw.toString())
            } catch (ignored: Throwable) {
                // never let the recorder itself break the crash path
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /**
     * If the previous connect attempt died mid-flight (native-layer
     * death leaves no Java trace), returns a report with the connect
     * breadcrumb trail — the last step the process reached — plus the
     * tail of the core's own crash log (libbox redirects Go panics to
     * CrashReport-hotshare.log in its working directory). Returns the
     * report once, then clears the trail.
     */
    fun consumeConnectReport(context: Context): String? {
        val session = ConnectTrace.unfinishedSession(context) ?: return null
        val builder = StringBuilder()
        builder.append(context.getString(R.string.crash_connect_incomplete))
        builder.append(session)
        val boxDir = File(context.filesDir, "hotshare/box")
        val liveLog = File(boxDir, "CrashReport-hotshare.log")
        val archived = File(boxDir, "crash_reports").listFiles()
            ?.filter { it.isFile && it.length() > 0 }
            ?.maxByOrNull { it.lastModified() }
        val source = when {
            liveLog.exists() && liveLog.length() > 0 -> liveLog
            archived != null -> archived
            else -> null
        }
        if (source != null) {
            val tail = try {
                source.readText().takeLast(3500)
            } catch (e: Exception) {
                null
            }
            if (!tail.isNullOrBlank()) {
                builder.append(context.getString(R.string.crash_core_log_header, source.name))
                builder.append(tail)
            }
        }
        ConnectTrace.clear(context)
        return builder.toString().take(6000)
    }

    /** Returns the saved trace once, then clears it. */
    fun consumeTrace(context: Context): String? {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return null
        val text = try {
            file.readText().take(6000)
        } catch (e: Exception) {
            null
        }
        try {
            file.delete()
        } catch (ignored: Exception) {
        }
        return text?.takeIf { it.isNotBlank() }
    }
}
