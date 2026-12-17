package com.lamb.phoneusage.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The exported file: one CSV per day. */
object DayCsv {

    const val HEADER = "start,end,seconds,kind,app,package,unlocked"

    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxxx")

    fun fileName(day: LocalDate): String = "phone-usage-$day.csv"

    fun rangeFileName(first: LocalDate, last: LocalDate): String = "phone-usage-${first}_to_$last.csv"

    /** The rows of one day, without the header. Each row ends with a line feed. */
    fun rows(intervals: List<Interval>, zone: ZoneId, label: (String) -> String): String {
        val sb = StringBuilder()
        for (iv in intervals) {
            sb.append(time(iv.start, zone)).append(',')
            sb.append(time(iv.end, zone)).append(',')
            sb.append(seconds(iv)).append(',')
            sb.append(iv.kind.label).append(',')
            when (iv.kind) {
                Kind.SCREEN -> sb.append(",,").append(if (iv.unlocked) "yes" else "no")
                Kind.APP -> sb.append(quote(label(iv.pkg))).append(',').append(quote(iv.pkg)).append(',')
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    fun file(intervals: List<Interval>, zone: ZoneId, label: (String) -> String): String =
        HEADER + "\n" + rows(intervals, zone, label)

    fun seconds(iv: Interval): Long = (iv.end - iv.start + 500) / 1000

    private fun time(ts: Long, zone: ZoneId): String = TIME.format(Instant.ofEpochMilli(ts).atZone(zone))

    private fun quote(s: String): String =
        if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + s.replace("\"", "\"\"") + "\""
        } else {
            s
        }
}

/** The figures shown on the app's screen for one day. */
data class DaySummary(
    val pickups: Int,
    val unlocks: Int,
    val screenSeconds: Long,
    val topApps: List<Pair<String, Long>>,   // package -> seconds, largest first
) {
    companion object {
        fun of(intervals: List<Interval>, top: Int = 5): DaySummary {
            val screens = intervals.filter { it.kind == Kind.SCREEN }
            val apps = intervals.filter { it.kind == Kind.APP }
                .groupBy { it.pkg }
                .mapValues { (_, v) -> v.sumOf { it.end - it.start } / 1000 }
                .toList()
                .sortedByDescending { it.second }
                .take(top)
            return DaySummary(
                pickups = screens.size,
                unlocks = screens.count { it.unlocked },
                screenSeconds = screens.sumOf { it.end - it.start } / 1000,
                topApps = apps,
            )
        }
    }
}
