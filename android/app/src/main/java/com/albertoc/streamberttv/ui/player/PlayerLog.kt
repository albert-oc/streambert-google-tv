package com.albertoc.streamberttv.ui.player

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Ring-buffer + file logger for player diagnostics.
 * File: Android/data/<pkg>/files/player-debug.log
 */
object PlayerLog {
    private const val TAG = "StreambertPlayer"
    private const val MAX_LINES = 400

    private val lines = CopyOnWriteArrayList<String>()
    private var file: File? = null
    private var enabled = false
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun configure(context: Context, enabled: Boolean) {
        this.enabled = enabled
        file = File(context.getExternalFilesDir(null), "player-debug.log")
        if (enabled) {
            i("logging-on file=${file?.absolutePath}")
        }
    }

    fun isEnabled(): Boolean = enabled

    fun clear() {
        lines.clear()
        runCatching { file?.writeText("") }
    }

    fun i(message: String) = append("I", message)
    fun w(message: String) = append("W", message)
    fun e(message: String, error: Throwable? = null) {
        append("E", if (error != null) "$message :: ${error.message}" else message)
        if (error != null) Log.e(TAG, message, error)
    }

    fun snapshot(limit: Int = 60): String =
        lines.takeLast(limit).joinToString("\n")

    fun allText(): String = lines.joinToString("\n")

    private fun append(level: String, message: String) {
        val line = "${timeFmt.format(Date())} $level $message"
        Log.d(TAG, message)
        if (!enabled && level == "I") {
            // Always keep warnings/errors lightly; full trail only when enabled.
        }
        if (enabled || level != "I") {
            lines.add(line)
            while (lines.size > MAX_LINES) lines.removeAt(0)
            if (enabled) {
                runCatching { file?.appendText(line + "\n") }
            }
        }
    }
}
