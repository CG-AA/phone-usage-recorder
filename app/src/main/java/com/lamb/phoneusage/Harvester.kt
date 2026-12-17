package com.lamb.phoneusage

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.PowerManager
import android.os.Process
import com.lamb.phoneusage.core.DayCsv
import com.lamb.phoneusage.core.EventType
import com.lamb.phoneusage.core.Interval
import com.lamb.phoneusage.core.RawMerge
import com.lamb.phoneusage.core.Sessionizer
import com.lamb.phoneusage.core.UsageEvent
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * One recording run: read Android's usage log, add it to the raw copy, and rewrite the
 * day files of the last few days. Called by the 12-hour schedule and by the app's screen.
 */
object Harvester {

    /** Each run rewrites today and this many days before it. */
    const val WINDOW_DAYS = 3L

    /** How far back a run reads after a long silence, and on the very first run. */
    const val MAX_BACK_DAYS = 10L

    /**
     * Raise this when the rules in core/Sessionizer.kt change. The next run then rebuilds
     * every day file from the raw copy, not only the last few days.
     */
    private const val RULES_VERSION = 2
    private const val KEY_RULES = "rulesVersion"

    private const val PREFS = "state"
    private const val KEY_LAST_GOOD = "lastGoodRun"
    private const val KEY_LAST_EVENTS = "lastEventCount"
    private const val KEY_LAST_ERROR = "lastError"

    private val lock = Any()

    sealed interface Outcome {
        data object NoAccess : Outcome
        data class Done(val eventsRead: Int, val rawDaysChanged: Int, val daysWritten: List<LocalDate>) : Outcome
    }

    @Suppress("DEPRECATION")
    fun hasUsageAccess(context: Context): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun lastGoodRun(context: Context): Long = prefs(context).getLong(KEY_LAST_GOOD, 0L)
    fun lastEventCount(context: Context): Int = prefs(context).getInt(KEY_LAST_EVENTS, 0)
    fun lastError(context: Context): String? = prefs(context).getString(KEY_LAST_ERROR, null)

    fun recordError(context: Context, e: Throwable) {
        prefs(context).edit().putString(KEY_LAST_ERROR, "${e.javaClass.simpleName}: ${e.message}").apply()
    }

    fun run(context: Context): Outcome = synchronized(lock) {
        if (!hasUsageAccess(context)) return Outcome.NoAccess

        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = Sessionizer.dayOf(now, zone)
        val raw = RawStore(context)

        // 1. Which days to read: the usual window, or back to the last good run if that is older.
        val earliest = today.minusDays(MAX_BACK_DAYS)
        val lastGood = lastGoodRun(context)
        var fromDay = today.minusDays(WINDOW_DAYS)
        if (lastGood == 0L) {
            fromDay = earliest
        } else {
            val lastDay = Sessionizer.dayOf(lastGood, zone)
            if (lastDay < fromDay) fromDay = maxOf(lastDay, earliest)
        }

        // 2. Read Android's log, from one day earlier than needed, and bring the raw copy up to date.
        //    A day is known to be complete in Android's log when the log returned something older.
        val readFromDay = fromDay.minusDays(1)
        val events = queryEvents(context, Sessionizer.startOfDay(readFromDay, zone), now)
        val oldestReadDay = events.firstOrNull()?.let { Sessionizer.dayOf(it.ts, zone) }
        val readByDay = events.groupBy { Sessionizer.dayOf(it.ts, zone) }
        var changedDays = 0
        var day = readFromDay
        while (day <= today) {
            val result = RawMerge.decide(
                stored = raw.readOrNull(day),
                read = readByDay[day] ?: emptyList(),
                isFirstDayOfRead = day == readFromDay,
                provenComplete = oldestReadDay != null && day > oldestReadDay,
            )
            if (result != null) {
                raw.write(day, result)
                changedDays++
            }
            day = day.plusDays(1)
        }

        // 3. Rebuild the day files of the window from the raw copy.
        //    On the first run the window starts at the oldest day Android still had.
        val firstRaw = raw.days().firstOrNull() ?: today
        val rulesChanged = prefs(context).getInt(KEY_RULES, 1) != RULES_VERSION
        val exportFrom = if (rulesChanged) firstRaw else maxOf(fromDay, firstRaw)
        val screenOn = context.getSystemService(PowerManager::class.java).isInteractive
        val byDay = derive(raw, exportFrom, today, zone, now, screenOn)

        val labels = Labels(context)
        labels.refresh(byDay.values.flatten().map { it.pkg }.filter { it.isNotEmpty() }.toSet())

        val export = ExportStore(context)
        for ((day, intervals) in byDay) {
            export.write(DayCsv.fileName(day), DayCsv.file(intervals, zone, labels::of))
        }

        prefs(context).edit()
            .putLong(KEY_LAST_GOOD, now)
            .putInt(KEY_LAST_EVENTS, events.size)
            .putInt(KEY_RULES, RULES_VERSION)
            .remove(KEY_LAST_ERROR)
            .apply()
        Outcome.Done(events.size, changedDays, byDay.keys.toList())
    }

    /** Sessions and pickups of one day, from the raw copy. For the app's screen. */
    fun day(context: Context, day: LocalDate): List<Interval> = synchronized(lock) {
        val zone = ZoneId.systemDefault()
        val screenOn = context.getSystemService(PowerManager::class.java).isInteractive
        derive(RawStore(context), day, day, zone, System.currentTimeMillis(), screenOn).getValue(day)
    }

    /** Builds one CSV for [first]..[last] in the cache folder, to hand to the share sheet. */
    fun shareFile(context: Context, first: LocalDate, last: LocalDate): File = synchronized(lock) {
        val zone = ZoneId.systemDefault()
        val screenOn = context.getSystemService(PowerManager::class.java).isInteractive
        val byDay = derive(RawStore(context), first, last, zone, System.currentTimeMillis(), screenOn)
        val labels = Labels(context)
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val name = if (first == last) DayCsv.fileName(first) else DayCsv.rangeFileName(first, last)
        val file = File(dir, name)
        file.bufferedWriter().use { w ->
            w.write(DayCsv.HEADER)
            w.write("\n")
            for (intervals in byDay.values) w.write(DayCsv.rows(intervals, zone, labels::of))
        }
        file
    }

    /**
     * Builds one CSV with every raw event of [first]..[last], to hand to the share sheet.
     * This is the unprocessed log, for finding out why a day file looks wrong.
     */
    fun rawShareFile(context: Context, first: LocalDate, last: LocalDate): File = synchronized(lock) {
        val zone = ZoneId.systemDefault()
        val raw = RawStore(context)
        val time = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx")
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "phone-usage-raw-${first}_to_$last.csv")
        file.bufferedWriter().use { w ->
            w.write("time,type,type_name,package,class\n")
            var d = first
            while (d <= last) {
                for (e in raw.read(d)) {
                    w.write(time.format(java.time.Instant.ofEpochMilli(e.ts).atZone(zone)))
                    w.write(",${e.type},${EventType.name(e.type)},${e.pkg},${e.cls}\n")
                }
                d = d.plusDays(1)
            }
        }
        file
    }

    /**
     * Sessions and pickups for every day from [first] to [last] (days with nothing get an
     * empty list).
     */
    private fun derive(
        raw: RawStore, first: LocalDate, last: LocalDate, zone: ZoneId, now: Long, screenOn: Boolean,
    ): Map<LocalDate, List<Interval>> {
        // One extra day on each side: a session can begin before midnight or end after it.
        val events = ArrayList<UsageEvent>()
        var d = first.minusDays(1)
        while (d <= last.plusDays(1)) {
            events.addAll(raw.read(d))
            d = d.plusDays(1)
        }
        // Periods still open at the end of the log: if the log reaches the present and the phone
        // is in use right now, they run until now. Otherwise the last event is the best known end.
        val reachesNow = last.plusDays(1) >= Sessionizer.dayOf(now, zone)
        val endTs = if (reachesNow && screenOn) now else events.lastOrNull()?.ts ?: now
        val split = Sessionizer.splitByDay(Sessionizer.sessionize(events, endTs), zone)
        val out = LinkedHashMap<LocalDate, List<Interval>>()
        d = first
        while (d <= last) {
            out[d] = split[d] ?: emptyList()
            d = d.plusDays(1)
        }
        return out
    }

    private fun queryEvents(context: Context, from: Long, to: Long): List<UsageEvent> {
        val usm = context.getSystemService(UsageStatsManager::class.java)
        val result = ArrayList<UsageEvent>()
        val cursor = usm.queryEvents(from, to) ?: return result
        val e = UsageEvents.Event()
        while (cursor.getNextEvent(e)) {
            result.add(UsageEvent(e.timeStamp, e.eventType, clean(e.packageName), clean(e.className)))
        }
        result.sortBy { it.ts }     // stable
        return result
    }

    private fun clean(s: String?): String =
        s?.replace(',', ';')?.replace('\n', ' ')?.replace('\r', ' ') ?: ""

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
