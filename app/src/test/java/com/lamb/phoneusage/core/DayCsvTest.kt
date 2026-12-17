package com.lamb.phoneusage.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class DayCsvTest {

    private val zone = ZoneId.of("Asia/Taipei")
    private fun at(h: Int, m: Int, sec: Int, ms: Int = 0) =
        ZonedDateTime.of(2026, 12, 15, h, m, sec, ms * 1_000_000, zone).toInstant().toEpochMilli()

    private val labels = mapOf("com.android.chrome" to "Chrome", "com.x.y" to "Notes, \"Pro\"")
    private fun label(pkg: String) = labels[pkg] ?: pkg

    @Test fun fileMatchesTheDocumentedFormat() {
        val csv = DayCsv.file(
            listOf(
                Interval(at(9, 51, 58), at(9, 58, 10), Kind.SCREEN, unlocked = true),
                Interval(at(9, 52, 3), at(9, 55, 41), Kind.APP, "com.android.chrome"),
                Interval(at(10, 30, 0), at(10, 30, 4, 600), Kind.SCREEN, unlocked = false),
            ),
            zone, ::label,
        )
        assertEquals(
            """
            start,end,seconds,kind,app,package,unlocked
            2026-12-15T09:51:58+08:00,2026-12-15T09:58:10+08:00,372,screen,,,yes
            2026-12-15T09:52:03+08:00,2026-12-15T09:55:41+08:00,218,app,Chrome,com.android.chrome,
            2026-12-15T10:30:00+08:00,2026-12-15T10:30:04+08:00,5,screen,,,no

            """.trimIndent(),
            csv,
        )
    }

    @Test fun emptyDayIsHeaderOnly() {
        assertEquals("start,end,seconds,kind,app,package,unlocked\n", DayCsv.file(emptyList(), zone, ::label))
    }

    @Test fun namesWithCommasOrQuotesAreQuoted() {
        val row = DayCsv.rows(listOf(Interval(at(9, 0, 0), at(9, 1, 0), Kind.APP, "com.x.y")), zone, ::label)
        assertEquals("2026-12-15T09:00:00+08:00,2026-12-15T09:01:00+08:00,60,app,\"Notes, \"\"Pro\"\"\",com.x.y,\n", row)
    }

    @Test fun appWithNoKnownNameUsesThePackage() {
        val row = DayCsv.rows(listOf(Interval(at(9, 0, 0), at(9, 0, 2), Kind.APP, "com.unknown")), zone, ::label)
        assertEquals("2026-12-15T09:00:00+08:00,2026-12-15T09:00:02+08:00,2,app,com.unknown,com.unknown,\n", row)
    }

    @Test fun utcOffsetIsWrittenAsNumbers() {
        val utc = ZoneId.of("UTC")
        val row = DayCsv.rows(listOf(Interval(0, 1000, Kind.SCREEN)), utc, ::label)
        assertEquals("1970-01-01T00:00:00+00:00,1970-01-01T00:00:01+00:00,1,screen,,,no\n", row)
    }

    @Test fun fileNames() {
        assertEquals("phone-usage-2026-12-15.csv", DayCsv.fileName(LocalDate.of(2026, 12, 15)))
        assertEquals(
            "phone-usage-2026-12-09_to_2026-12-15.csv",
            DayCsv.rangeFileName(LocalDate.of(2026, 12, 9), LocalDate.of(2026, 12, 15)),
        )
    }

    @Test fun summaryCountsPickupsAndRanksApps() {
        val s = DaySummary.of(
            listOf(
                Interval(at(9, 0, 0), at(9, 10, 0), Kind.SCREEN, unlocked = true),
                Interval(at(9, 0, 5), at(9, 4, 5), Kind.APP, "a"),
                Interval(at(9, 4, 5), at(9, 9, 5), Kind.APP, "b"),
                Interval(at(11, 0, 0), at(11, 0, 5), Kind.SCREEN, unlocked = false),
                Interval(at(12, 0, 0), at(12, 3, 0), Kind.SCREEN, unlocked = true),
                Interval(at(12, 0, 1), at(12, 3, 0), Kind.APP, "a"),
            ),
        )
        assertEquals(3, s.pickups)
        assertEquals(2, s.unlocks)
        assertEquals(785L, s.screenSeconds)
        assertEquals(listOf("a" to 419L, "b" to 300L), s.topApps)
    }
}
