package com.example.diagnostics

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Records diagnostic metadata only. Fatal errors are still delegated to Android. */
object CrashFileLogger {
    private const val PREFS = "crash_diagnostics"
    private const val KEY_PENDING = "pending_crash_notice"
    private const val MAX_LOG_BYTES = 512 * 1024L
    @Volatile private var appContext: Context? = null

    fun install(context: Context) {
        appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            record(thread, error)
            previous?.uncaughtException(thread, error)
        }
    }

    fun consumePendingCrashNotice(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val pending = prefs.getBoolean(KEY_PENDING, false)
        if (pending) prefs.edit().putBoolean(KEY_PENDING, false).apply()
        return pending
    }

    private fun record(thread: Thread, error: Throwable) {
        val context = appContext ?: return
        try {
            val file = File(context.filesDir, "diagnostics/crash.log")
            file.parentFile?.mkdirs()
            if (file.exists() && file.length() > MAX_LOG_BYTES) {
                val previousFile = File(file.parentFile, "crash.previous.log")
                if (previousFile.exists()) previousFile.delete()
                file.renameTo(previousFile)
            }
            val writer = StringWriter()
            error.printStackTrace(PrintWriter(writer))
            val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US).format(Date())
            file.appendText("\n[$stamp] FATAL thread=${thread.name} type=${error.javaClass.name}\n" +
                writer.toString().take(48_000))
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_PENDING, true).apply()
        } catch (_: Throwable) {
            // Diagnostics must never replace the original crash.
        }
    }
}
