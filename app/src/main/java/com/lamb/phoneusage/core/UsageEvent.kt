package com.lamb.phoneusage.core

/** One line of Android's usage event log, as returned by UsageStatsManager.queryEvents. */
data class UsageEvent(val ts: Long, val type: Int, val pkg: String, val cls: String) {

    /** Raw archive line: `ts,type,package,class`. Package and class names never contain commas. */
    fun toRawLine(): String = "$ts,$type,$pkg,$cls"

    companion object {
        fun fromRawLine(line: String): UsageEvent? {
            val p = line.split(',', limit = 4)
            if (p.size < 4) return null
            val ts = p[0].toLongOrNull() ?: return null
            val type = p[1].toIntOrNull() ?: return null
            return UsageEvent(ts, type, p[2], p[3])
        }
    }
}

/** Values of android.app.usage.UsageEvents.Event that the sessionizer reads. */
object EventType {
    const val ACTIVITY_RESUMED = 1
    const val ACTIVITY_PAUSED = 2
    const val SCREEN_INTERACTIVE = 15
    const val SCREEN_NON_INTERACTIVE = 16
    const val KEYGUARD_SHOWN = 17
    const val KEYGUARD_HIDDEN = 18
    const val ACTIVITY_STOPPED = 23
    const val DEVICE_SHUTDOWN = 26
    const val DEVICE_STARTUP = 27

    /** Android's names for the event types, for the readable raw export. */
    private val NAMES = mapOf(
        1 to "ACTIVITY_RESUMED", 2 to "ACTIVITY_PAUSED", 3 to "END_OF_DAY", 4 to "CONTINUE_PREVIOUS_DAY",
        5 to "CONFIGURATION_CHANGE", 6 to "SYSTEM_INTERACTION", 7 to "USER_INTERACTION",
        8 to "SHORTCUT_INVOCATION", 9 to "CHOOSER_ACTION", 10 to "NOTIFICATION_SEEN",
        11 to "STANDBY_BUCKET_CHANGED", 12 to "NOTIFICATION_INTERRUPTION", 13 to "SLICE_PINNED_PRIV",
        14 to "SLICE_PINNED", 15 to "SCREEN_INTERACTIVE", 16 to "SCREEN_NON_INTERACTIVE",
        17 to "KEYGUARD_SHOWN", 18 to "KEYGUARD_HIDDEN", 19 to "FOREGROUND_SERVICE_START",
        20 to "FOREGROUND_SERVICE_STOP", 21 to "CONTINUING_FOREGROUND_SERVICE",
        22 to "ROLLOVER_FOREGROUND_SERVICE", 23 to "ACTIVITY_STOPPED", 24 to "ACTIVITY_DESTROYED",
        25 to "FLUSH_TO_DISK", 26 to "DEVICE_SHUTDOWN", 27 to "DEVICE_STARTUP", 28 to "USER_UNLOCKED",
        29 to "USER_STOPPED", 30 to "LOCUS_ID_SET", 31 to "APP_COMPONENT_USED",
    )

    fun name(type: Int): String = NAMES[type] ?: "TYPE_$type"
}

enum class Kind(val label: String) { SCREEN("screen"), APP("app") }

/**
 * A period of time, in epoch milliseconds.
 * SCREEN: the screen was on from [start] to [end]; [unlocked] tells if the phone was unlocked in it.
 * APP: [pkg] was the foreground app from [start] to [end].
 */
data class Interval(
    val start: Long,
    val end: Long,
    val kind: Kind,
    val pkg: String = "",
    val unlocked: Boolean = false,
)
