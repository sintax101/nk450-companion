// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Diagnostic log kept in memory and in a private file. Never pass passwords or serials to it. */
object AppLog {
    private const val MAX_FILE_BYTES = 2_000_000L
    private val lines = ArrayDeque<String>()
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private var file: File? = null

    @Synchronized
    fun init(context: Context) {
        val f = File(File(context.filesDir, "logs").apply { mkdirs() }, "nk450-log.txt")
        if (f.length() > MAX_FILE_BYTES) f.delete()
        file = f
        log("==== app start, Android ${android.os.Build.VERSION.RELEASE}, ${android.os.Build.MODEL} ====")
    }

    @Synchronized
    fun log(message: String) {
        val line = "${stamp.format(Date())} $message"
        lines.addLast(line)
        while (lines.size > 400) lines.removeFirst()
        android.util.Log.i("NK450", message)
        try { file?.appendText(line + "\n") } catch (e: java.io.IOException) {
            android.util.Log.e("NK450", "log file write failed", e)
        }
    }

    @Synchronized fun tail(n: Int): String = lines.takeLast(n).joinToString("\n")
    fun logFile(): File? = file
}
