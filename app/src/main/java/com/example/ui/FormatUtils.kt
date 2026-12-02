package com.example.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FormatUtils {
    private val timeFormat = SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault())

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var idx = 0
        while (value >= 1024.0 && idx < units.lastIndex) {
            value /= 1024.0
            idx++
        }
        return if (idx == 0) "$bytes B" else String.format(Locale.US, "%.1f %s", value, units[idx])
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0) return "0 KB/s"
        return "${formatBytes(bytesPerSec)}/s"
    }

    fun formatTimestamp(ts: Long): String {
        if (ts <= 0) return "Never"
        return timeFormat.format(Date(ts))
    }

    fun shortFingerprint(fp: String): String {
        if (fp.length <= 16) return fp
        return "${fp.take(8)}...${fp.takeLast(8)}".uppercase(Locale.US)
    }

    fun formatUptime(seconds: Long): String {
        if (seconds <= 0L) return "0m"
        val days = seconds / 86400
        val hrs = (seconds % 86400) / 3600
        val mins = (seconds % 3600) / 60
        return buildString {
            if (days > 0) append("${days}d ")
            if (hrs > 0 || days > 0) append("${hrs}h ")
            append("${mins}m")
        }.trim()
    }
}
