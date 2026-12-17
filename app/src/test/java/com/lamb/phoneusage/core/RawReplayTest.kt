package com.lamb.phoneusage.core

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.OffsetDateTime
import java.time.ZoneId

/**
 * Developer tool, not a check: turns a file from "Export raw log" into the day-file format
 * with the current rules, so a rule change can be tried on real data.
 *
 *   PHONE_USAGE_RAW=/path/raw.csv ./gradlew testDebugUnitTest --tests '*RawReplayTest*'
 *
 * Writes /path/raw.csv.replayed.csv. Skipped when the variable is not set.
 */
class RawReplayTest {
    @Test fun replay() {
        val path = System.getenv("PHONE_USAGE_RAW")
        assumeTrue(path != null)
        val events = File(path!!).readLines().drop(1).map { line ->
            val p = line.split(',', limit = 5)
            UsageEvent(OffsetDateTime.parse(p[0]).toInstant().toEpochMilli(), p[1].toInt(), p[3], p[4])
        }
        val zone = ZoneId.of(System.getenv("PHONE_USAGE_ZONE") ?: "Asia/Taipei")
        val days = Sessionizer.splitByDay(Sessionizer.sessionize(events, events.last().ts), zone)
        File("$path.replayed.csv").writeText(
            DayCsv.HEADER + "\n" + days.values.joinToString("") { DayCsv.rows(it, zone) { pkg -> pkg } },
        )
    }
}
