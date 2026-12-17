package com.lamb.phoneusage.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Turns the raw event log into screen-on periods (pickups) and foreground app sessions. */
object Sessionizer {

    /** Two sessions of the same app this close together are one session (moving between its screens). */
    const val MERGE_GAP_MS = 2_000L

    /** App sessions shorter than this are dropped (apps that only flash past during a switch). */
    const val MIN_APP_MS = 1_000L

    /**
     * A screen-on period that shows only the lock screen cannot last. If the log stays silent
     * for longer than this in that state, Android missed the screen-off (seen on a Pixel, Android 17:
     * the log said "screen on" all night with the phone locked and nothing in front).
     */
    const val LOCK_SCREEN_IDLE_MS = 120_000L

    /** How long such a period is taken to have lasted after its last event. */
    const val LOCK_SCREEN_TAIL_MS = 10_000L

    /**
     * On a Pixel the log often shows the screen "on" again within a second of a screen-off,
     * together with "locked", and "off" again some seconds later. If nothing is unlocked or
     * opened in such a period it is the tail of putting the phone down, not a pickup, and is left out.
     */
    const val SCREEN_OFF_ECHO_MS = 1_500L

    private val HANDLED = setOf(
        EventType.ACTIVITY_RESUMED, EventType.ACTIVITY_PAUSED, EventType.ACTIVITY_STOPPED,
        EventType.SCREEN_INTERACTIVE, EventType.SCREEN_NON_INTERACTIVE,
        EventType.KEYGUARD_SHOWN, EventType.KEYGUARD_HIDDEN, EventType.DEVICE_SHUTDOWN,
    )

    /**
     * @param events the event log, oldest first.
     * @param endTs where to cut periods that are still open when the log ends
     *   (the time of the query when the phone is in use, else the time of the last event).
     */
    fun sessionize(events: List<UsageEvent>, endTs: Long): List<Interval> {
        val out = ArrayList<Interval>()

        // Foreground apps. An app is in front while at least one of its activities is resumed.
        val resumed = HashMap<String, HashMap<String, Int>>()   // package -> class -> resumed count
        val awaitingStop = HashMap<String, Int>()               // "package/class" -> paused, not yet stopped
        val open = LinkedHashMap<String, Long>()                // package -> session start
        val pending = LinkedHashMap<String, Interval>()         // closed, but may still continue

        // Screen and lock state. null means "not known yet".
        var screenStart: Long? = null
        var screenUnlocked = false
        var screenLockKnown = false
        var screenSawApp = false
        var locked: Boolean? = null
        var lastTs = 0L                 // time of the last event that changed anything
        var screenLost = false          // a screen period was ended by the lock-screen rule
        var lastScreenEnd = Long.MIN_VALUE / 2

        fun emitApp(iv: Interval) {
            if (iv.end - iv.start >= MIN_APP_MS) out.add(iv)
        }

        fun closeApps(ts: Long) {
            for (iv in pending.values) emitApp(iv)
            pending.clear()
            for ((pkg, start) in open) emitApp(Interval(start, maxOf(start, ts), Kind.APP, pkg))
            open.clear()
            resumed.clear()
            awaitingStop.clear()
        }

        /** One resumed activity of [pkg] left the foreground at [ts]. */
        fun leave(pkg: String, cls: String, ts: Long): Boolean {
            val classes = resumed[pkg] ?: return false
            val n = classes[cls] ?: return false
            if (n <= 1) classes.remove(cls) else classes[cls] = n - 1
            if (classes.isEmpty()) {
                resumed.remove(pkg)
                val start = open.remove(pkg)
                if (start != null) pending[pkg] = Interval(start, maxOf(start, ts), Kind.APP, pkg)
            }
            return true
        }

        fun closeScreen(ts: Long) {
            val start = screenStart ?: return
            val unlocked = screenUnlocked || (!screenLockKnown && screenSawApp)
            val echo = !unlocked && !screenSawApp && start - lastScreenEnd <= SCREEN_OFF_ECHO_MS
            if (!echo) out.add(Interval(start, maxOf(start, ts), Kind.SCREEN, unlocked = unlocked))
            lastScreenEnd = maxOf(start, ts)
            screenStart = null
        }

        fun startScreen(ts: Long) {
            screenStart = ts
            screenUnlocked = locked == false
            screenLockKnown = locked != null
            screenSawApp = open.isNotEmpty()
            screenLost = false
        }

        /** Ends a lock-screen-only period that the log left open; see [LOCK_SCREEN_IDLE_MS]. */
        fun endForgottenLockScreen(nextTs: Long) {
            if (screenStart != null && locked == true && open.isEmpty() && nextTs - lastTs > LOCK_SCREEN_IDLE_MS) {
                closeApps(lastTs)
                closeScreen(lastTs + LOCK_SCREEN_TAIL_MS)
                screenLost = true
            }
        }

        for (e in events) {
            if (e.type !in HANDLED) continue
            endForgottenLockScreen(e.ts)
            // After such a cut the log will not announce the next screen-on either:
            // the first sign of use starts the new period.
            if (screenLost && screenStart == null &&
                (e.type == EventType.ACTIVITY_RESUMED || e.type == EventType.KEYGUARD_HIDDEN)
            ) {
                startScreen(e.ts)
            }
            lastTs = e.ts
            when (e.type) {
                EventType.ACTIVITY_RESUMED -> {
                    val classes = resumed.getOrPut(e.pkg) { HashMap() }
                    classes[e.cls] = (classes[e.cls] ?: 0) + 1
                    if (e.pkg !in open) {
                        val before = pending.remove(e.pkg)
                        if (before != null && e.ts - before.end <= MERGE_GAP_MS) {
                            open[e.pkg] = before.start
                        } else {
                            if (before != null) emitApp(before)
                            open[e.pkg] = e.ts
                        }
                    }
                    screenSawApp = true
                }

                EventType.ACTIVITY_PAUSED -> {
                    if (leave(e.pkg, e.cls, e.ts)) {
                        val key = e.pkg + "/" + e.cls
                        awaitingStop[key] = (awaitingStop[key] ?: 0) + 1
                    }
                }

                EventType.ACTIVITY_STOPPED -> {
                    // Normally "stopped" follows "paused" and means nothing new. When an app
                    // crashes or is killed, Android logs "stopped" with no "paused" before it.
                    val key = e.pkg + "/" + e.cls
                    val n = awaitingStop[key] ?: 0
                    when {
                        n > 1 -> awaitingStop[key] = n - 1
                        n == 1 -> awaitingStop.remove(key)
                        else -> leave(e.pkg, e.cls, e.ts)
                    }
                }

                EventType.SCREEN_INTERACTIVE -> {
                    if (screenStart == null) startScreen(e.ts)
                }

                EventType.SCREEN_NON_INTERACTIVE -> {
                    closeApps(e.ts)
                    closeScreen(e.ts)
                }

                EventType.KEYGUARD_HIDDEN -> {
                    locked = false
                    screenLockKnown = true
                    if (screenStart != null) screenUnlocked = true
                }

                EventType.KEYGUARD_SHOWN -> {
                    locked = true
                    screenLockKnown = true
                    // Locked before anything was opened: this screen period was not an unlocked one.
                    if (screenStart != null && !screenSawApp) screenUnlocked = false
                }

                EventType.DEVICE_SHUTDOWN -> {
                    // Android writes this when it starts again, dated at the last moment it knows
                    // the phone was still running (also after a crash or a flat battery). So it
                    // ends everything from before the restart.
                    closeApps(e.ts)
                    closeScreen(e.ts)
                    locked = null
                }

                // DEVICE_STARTUP needs no action. It comes after the shutdown event above and
                // after the first events of the new boot (screen on, launcher), which must stay open.
            }
        }

        endForgottenLockScreen(endTs)
        closeApps(endTs)
        closeScreen(endTs)

        out.sortWith(compareBy<Interval> { it.start }.thenBy { it.kind.ordinal }.thenBy { it.end })
        return out
    }

    /** Cuts every interval at local midnight and groups the pieces by the day they fall in. */
    fun splitByDay(intervals: List<Interval>, zone: ZoneId): Map<LocalDate, List<Interval>> {
        val days = sortedMapOf<LocalDate, MutableList<Interval>>()
        for (iv in intervals) {
            var start = iv.start
            while (true) {
                val day = dayOf(start, zone)
                val nextMidnight = startOfDay(day.plusDays(1), zone)
                if (iv.end <= nextMidnight) {
                    days.getOrPut(day) { ArrayList() }.add(iv.copy(start = start))
                    break
                }
                days.getOrPut(day) { ArrayList() }.add(iv.copy(start = start, end = nextMidnight))
                start = nextMidnight
            }
        }
        return days
    }

    fun dayOf(ts: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate()

    fun startOfDay(day: LocalDate, zone: ZoneId): Long = day.atStartOfDay(zone).toInstant().toEpochMilli()
}
