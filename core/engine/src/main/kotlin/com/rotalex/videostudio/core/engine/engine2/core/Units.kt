package com.rotalex.videostudio.core.engine.engine2.core

import kotlin.math.abs

/**
 * Human-facing unit formatting/parsing with exact, locale-independent
 * output (reports and CLI surfaces must render identically everywhere).
 */
object Units {
    fun bytes(bytes: Long): String {
        require(bytes >= 0)
        val units = listOf("B", "KiB", "MiB", "GiB", "TiB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        return if (unit == 0) "$bytes B" else "%.2f %s".format(value, units[unit])
    }

    fun parseBytes(text: String): Long? {
        val match =
            Regex("""^\s*([0-9]+(?:\.[0-9]+)?)\s*(B|KiB|MiB|GiB|TiB|KB|MB|GB)?\s*$""")
                .matchEntire(text) ?: return null
        val value = match.groupValues[1].toDoubleOrNull() ?: return null
        val multiplier =
            when (match.groupValues[2]) {
                "", "B" -> 1.0
                "KiB" -> 1024.0
                "MiB" -> 1024.0 * 1024
                "GiB" -> 1024.0 * 1024 * 1024
                "TiB" -> 1024.0 * 1024 * 1024 * 1024
                "KB" -> 1000.0
                "MB" -> 1000.0 * 1000
                "GB" -> 1000.0 * 1000 * 1000
                else -> return null
            }
        return (value * multiplier).toLong()
    }

    /** Duration as 1h02m03.250s style, compact. */
    fun duration(millis: Long): String {
        val sign = if (millis < 0) "-" else ""
        val absMillis = abs(millis)
        val hours = absMillis / 3_600_000
        val minutes = (absMillis / 60_000) % 60
        val seconds = (absMillis / 1000) % 60
        val ms = absMillis % 1000
        return when {
            hours > 0 -> "%s%dh%02dm%02d.%03ds".format(sign, hours, minutes, seconds, ms)
            minutes > 0 -> "%s%dm%02d.%03ds".format(sign, minutes, seconds, ms)
            else -> "%s%d.%03ds".format(sign, seconds, ms)
        }
    }

    fun parseDuration(text: String): Long? {
        val trimmed = text.trim()
        // Plain milliseconds.
        trimmed.toLongOrNull()?.let { return it }
        val match =
            Regex("""^(?:(\d+)h)?(?:(\d+)m)?(?:(\d+(?:\.\d+)?)s)?$""").matchEntire(trimmed)
                ?: return null
        val (h, m, s) = match.destructured
        if (h.isEmpty() && m.isEmpty() && s.isEmpty()) return null
        val hours = h.toLongOrNull() ?: 0
        val minutes = m.toLongOrNull() ?: 0
        val seconds = s.toDoubleOrNull() ?: 0.0
        return hours * 3_600_000 + minutes * 60_000 + (seconds * 1000).toLong()
    }

    /** Bitrate as kbps/Mbps. */
    fun bitrate(bitsPerSecond: Long): String =
        when {
            bitsPerSecond >= 1_000_000 -> "%.2f Mbps".format(bitsPerSecond / 1_000_000.0)
            bitsPerSecond >= 1000 -> "%.1f kbps".format(bitsPerSecond / 1000.0)
            else -> "$bitsPerSecond bps"
        }

    fun percent(
        fraction: Double,
        decimals: Int = 1,
    ): String = "%.${decimals}f%%".format(fraction * 100)

    /** Signed delta with unit, for regression reports. */
    fun signedDelta(
        value: Double,
        unit: String,
        decimals: Int = 2,
    ): String {
        val sign = if (value > 0) "+" else ""
        return "$sign%.${decimals}f %s".format(value, unit)
    }
}
