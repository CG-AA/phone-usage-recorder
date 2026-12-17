package com.lamb.phoneusage.core

/**
 * Decides what the raw copy of one day becomes after a new read of Android's log.
 *
 * Normally the new read holds everything stored before plus what happened since, and it simply
 * replaces the stored day. Two rare cases need care:
 *
 * - When the phone's clock is corrected by more than 2 seconds, Android re-dates its whole log by
 *   the same amount. Adding the new read to the stored events would then keep every event twice,
 *   a little apart. So a day that Android provably still holds in full replaces the stored day.
 * - When Android has lost part of its log, the new read is poorer than the stored day. Then the
 *   two are joined, so nothing already saved is lost.
 */
object RawMerge {

    /** A new read with fewer events than this share of the stored day counts as "Android lost data". */
    const val MIN_SHARE = 0.8

    /**
     * @param stored what the raw copy holds for the day, or null if there is no file yet.
     * @param read what Android returned for the day in this run.
     * @param isFirstDayOfRead the read began at this day's midnight; it is read only to give context.
     * @param provenComplete Android returned events older than this day, so it still holds all of it.
     * @return the events to store, or null to leave the stored day as it is.
     */
    fun decide(
        stored: List<UsageEvent>?,
        read: List<UsageEvent>,
        isFirstDayOfRead: Boolean,
        provenComplete: Boolean,
    ): List<UsageEvent>? {
        if (stored == null) return if (read.isEmpty()) null else sorted(read)
        if (isFirstDayOfRead) return null
        if (provenComplete && read.size >= stored.size * MIN_SHARE) {
            val result = sorted(read)
            return if (result == stored) null else result
        }
        val union = LinkedHashSet(stored)
        if (!union.addAll(read)) return null
        return sorted(union)
    }

    /** Oldest first. The sort is stable: events of the same millisecond keep their order. */
    private fun sorted(events: Collection<UsageEvent>): List<UsageEvent> = events.sortedBy { it.ts }
}
