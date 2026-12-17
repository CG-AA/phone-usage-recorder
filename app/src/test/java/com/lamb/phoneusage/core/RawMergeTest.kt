package com.lamb.phoneusage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RawMergeTest {

    private fun e(ts: Long, type: Int = 1, pkg: String = "a") = UsageEvent(ts, type, pkg, "Main")
    private fun day(vararg ts: Long) = ts.map { e(it) }

    @Test fun firstReadOfADayIsStored() {
        assertEquals(day(1, 2, 3), RawMerge.decide(null, day(3, 1, 2), isFirstDayOfRead = false, provenComplete = false))
        assertEquals(day(1, 2), RawMerge.decide(null, day(1, 2), isFirstDayOfRead = true, provenComplete = false))
    }

    @Test fun nothingReadAndNothingStoredWritesNothing() {
        assertNull(RawMerge.decide(null, emptyList(), isFirstDayOfRead = false, provenComplete = true))
    }

    @Test fun laterReadWithMoreEventsReplacesTheDay() {
        assertEquals(
            day(1, 2, 3, 4),
            RawMerge.decide(day(1, 2), day(1, 2, 3, 4), isFirstDayOfRead = false, provenComplete = true),
        )
    }

    @Test fun sameReadChangesNothing() {
        assertNull(RawMerge.decide(day(1, 2, 3), day(1, 2, 3), isFirstDayOfRead = false, provenComplete = true))
        assertNull(RawMerge.decide(day(1, 2, 3), day(1, 2, 3), isFirstDayOfRead = false, provenComplete = false))
    }

    @Test fun afterAClockCorrectionTheReDatedDayReplacesTheOldOne() {
        // Android moved every event by +5000 ms. Keeping both copies would double the day.
        val stored = day(1000, 2000, 3000, 4000, 5000)
        val read = day(6000, 7000, 8000, 9000, 10000, 11000)
        assertEquals(read, RawMerge.decide(stored, read, isFirstDayOfRead = false, provenComplete = true))
    }

    @Test fun theContextDayOfTheReadIsLeftAlone() {
        assertNull(RawMerge.decide(day(1000, 2000), day(6000, 7000), isFirstDayOfRead = true, provenComplete = false))
    }

    @Test fun aMuchPoorerReadIsJoinedNotTrusted() {
        // Android lost most of the day: keep what was saved and add what is new.
        val stored = day(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
        assertEquals(
            day(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11),
            RawMerge.decide(stored, day(9, 10, 11), isFirstDayOfRead = false, provenComplete = true),
        )
        assertNull(RawMerge.decide(stored, emptyList(), isFirstDayOfRead = false, provenComplete = true))
    }

    @Test fun aDayAndroidMayHoldOnlyInPartIsJoined() {
        // Oldest day Android still has: its early events may already be gone from Android's log.
        assertEquals(
            day(1, 2, 3, 4, 5),
            RawMerge.decide(day(1, 2, 3), day(3, 4, 5), isFirstDayOfRead = false, provenComplete = false),
        )
    }

    @Test fun eventsOfTheSameMillisecondKeepTheirOrder() {
        val read = listOf(e(5, 2, "old"), e(5, 1, "new"), e(1, 15, "android"))
        assertEquals(
            listOf(e(1, 15, "android"), e(5, 2, "old"), e(5, 1, "new")),
            RawMerge.decide(null, read, isFirstDayOfRead = false, provenComplete = true),
        )
    }
}
