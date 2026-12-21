package com.example.common

import com.google.firebase.Timestamp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * minSdk 24-safe date/time formatting helpers using Calendar & SimpleDateFormat (no java.time.*).
 */
object EventDateTimeFormatter {
    private val dateFormat: SimpleDateFormat
        get() = SimpleDateFormat("EEE, MMM d", Locale.getDefault())

    private val fullDateFormat: SimpleDateFormat
        get() = SimpleDateFormat("EEE, MMM d, yyyy", Locale.getDefault())

    private val timeFormat: SimpleDateFormat
        get() = SimpleDateFormat("h:mm a", Locale.getDefault())

    private val shortDateTimeFormat: SimpleDateFormat
        get() = SimpleDateFormat("MMM d • h:mm a", Locale.getDefault())

    fun formatDate(millis: Long): String = dateFormat.format(Date(millis))

    fun formatFullDate(millis: Long): String = fullDateFormat.format(Date(millis))

    fun formatTime(hourOfDay: Int, minute: Int): String {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hourOfDay)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return timeFormat.format(cal.time)
    }

    fun formatScheduleLabel(startMillis: Long, endMillis: Long?): String {
        val startDate = Date(startMillis)
        val startPart = "${dateFormat.format(startDate)} • ${timeFormat.format(startDate)}"
        if (endMillis == null || endMillis <= startMillis) {
            return startPart.take(80)
        }
        val endDate = Date(endMillis)
        val sameDay = isSameLocalDay(startMillis, endMillis)
        val endPart = if (sameDay) {
            timeFormat.format(endDate)
        } else {
            shortDateTimeFormat.format(endDate)
        }
        return "$startPart – $endPart".take(80)
    }

    fun formatCommentTimestamp(timestamp: Timestamp?): String {
        if (timestamp == null) return "Just now"
        val millis = timestamp.toDate().time
        val diffMs = System.currentTimeMillis() - millis
        return when {
            diffMs < 60_000L -> "Just now"
            diffMs < 3_600_000L -> "${diffMs / 60_000L}m ago"
            diffMs < 86_400_000L -> "${diffMs / 3_600_000L}h ago"
            else -> shortDateTimeFormat.format(Date(millis))
        }
    }

    /**
     * Converts Material 3 DatePicker UTC midnight millis + local hour/minute into local epoch millis.
     */
    fun combineUtcDateAndLocalTime(utcDateMillis: Long, hourOfDay: Int, minute: Int): Long {
        val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = utcDateMillis
        }
        val localCal = Calendar.getInstance().apply {
            set(Calendar.YEAR, utcCal.get(Calendar.YEAR))
            set(Calendar.MONTH, utcCal.get(Calendar.MONTH))
            set(Calendar.DAY_OF_MONTH, utcCal.get(Calendar.DAY_OF_MONTH))
            set(Calendar.HOUR_OF_DAY, hourOfDay)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return localCal.timeInMillis
    }

    fun localMillisToUtcDateMillis(localMillis: Long): Long {
        val localCal = Calendar.getInstance().apply { timeInMillis = localMillis }
        val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(Calendar.YEAR, localCal.get(Calendar.YEAR))
            set(Calendar.MONTH, localCal.get(Calendar.MONTH))
            set(Calendar.DAY_OF_MONTH, localCal.get(Calendar.DAY_OF_MONTH))
        }
        return utcCal.timeInMillis
    }

    fun extractHourAndMinute(localMillis: Long): Pair<Int, Int> {
        val cal = Calendar.getInstance().apply { timeInMillis = localMillis }
        return cal.get(Calendar.HOUR_OF_DAY) to cal.get(Calendar.MINUTE)
    }

    private fun isSameLocalDay(a: Long, b: Long): Boolean {
        val c1 = Calendar.getInstance().apply { timeInMillis = a }
        val c2 = Calendar.getInstance().apply { timeInMillis = b }
        return c1.get(Calendar.YEAR) == c2.get(Calendar.YEAR) &&
            c1.get(Calendar.DAY_OF_YEAR) == c2.get(Calendar.DAY_OF_YEAR)
    }
}
