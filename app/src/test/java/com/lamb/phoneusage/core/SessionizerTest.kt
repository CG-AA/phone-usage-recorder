package com.lamb.phoneusage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class SessionizerTest {

    private val zone = ZoneId.of("Asia/Taipei")
    private val t0 = ZonedDateTime.of(2026, 12, 15, 9, 0, 0, 0, zone).toInstant().toEpochMilli()

    /** Seconds after 09:00:00 local time on 2026-12-15. */
    private fun s(sec: Double) = t0 + (sec * 1000).toLong()
    private fun s(sec: Int) = s(sec.toDouble())

    private fun resume(sec: Double, pkg: String, cls: String = "Main") = UsageEvent(s(sec), EventType.ACTIVITY_RESUMED, pkg, cls)
    private fun pause(sec: Double, pkg: String, cls: String = "Main") = UsageEvent(s(sec), EventType.ACTIVITY_PAUSED, pkg, cls)
    private fun stop(sec: Double, pkg: String, cls: String = "Main") = UsageEvent(s(sec), EventType.ACTIVITY_STOPPED, pkg, cls)
    private fun sys(sec: Double, type: Int) = UsageEvent(s(sec), type, "android", "")
    private fun screenOn(sec: Double) = sys(sec, EventType.SCREEN_INTERACTIVE)
    private fun screenOff(sec: Double) = sys(sec, EventType.SCREEN_NON_INTERACTIVE)
    private fun lock(sec: Double) = sys(sec, EventType.KEYGUARD_SHOWN)
    private fun unlock(sec: Double) = sys(sec, EventType.KEYGUARD_HIDDEN)

    private fun run(vararg e: UsageEvent, end: Long = s(100_000)) = Sessionizer.sessionize(e.toList(), end)
    private fun List<Interval>.apps() = filter { it.kind == Kind.APP }
    private fun List<Interval>.screens() = filter { it.kind == Kind.SCREEN }

    @Test fun appSwitchGivesOneSessionPerApp() {
        val out = run(
            screenOn(0.0), unlock(1.0),
            resume(1.0, "launcher"), pause(5.0, "launcher"),
            resume(5.1, "chrome"), pause(65.0, "chrome"),
            resume(65.1, "mail"), pause(95.0, "mail"),
            screenOff(95.5),
        )
        assertEquals(
            listOf(
                Interval(s(1), s(5), Kind.APP, "launcher"),
                Interval(s(5.1), s(65), Kind.APP, "chrome"),
                Interval(s(65.1), s(95), Kind.APP, "mail"),
            ),
            out.apps(),
        )
        assertEquals(listOf(Interval(s(0), s(95.5), Kind.SCREEN, unlocked = true)), out.screens())
    }

    @Test fun movingBetweenScreensOfOneAppIsOneSession() {
        // Android logs "pause old screen" then "resume new screen" a few milliseconds apart.
        val out = run(
            screenOn(0.0), unlock(0.5),
            resume(1.0, "chrome", "Tabs"), pause(20.0, "chrome", "Tabs"),
            resume(20.05, "chrome", "Settings"), pause(40.0, "chrome", "Settings"),
            resume(40.02, "chrome", "Tabs"), pause(60.0, "chrome", "Tabs"),
            screenOff(61.0),
        )
        assertEquals(listOf(Interval(s(1), s(60), Kind.APP, "chrome")), out.apps())
    }

    @Test fun resumeOfNextScreenBeforePauseOfOldOneKeepsSessionOpen() {
        val out = run(
            screenOn(0.0),
            resume(1.0, "chrome", "A"), resume(10.0, "chrome", "B"), pause(10.01, "chrome", "A"),
            pause(30.0, "chrome", "B"),
            screenOff(31.0),
        )
        assertEquals(listOf(Interval(s(1), s(30), Kind.APP, "chrome")), out.apps())
    }

    @Test fun twoCopiesOfTheSameScreenAreCounted() {
        val out = run(
            screenOn(0.0),
            resume(1.0, "docs", "Doc"), resume(10.0, "docs", "Doc"), pause(10.01, "docs", "Doc"),
            pause(30.0, "docs", "Doc"),
            screenOff(31.0),
        )
        assertEquals(listOf(Interval(s(1), s(30), Kind.APP, "docs")), out.apps())
    }

    @Test fun returningToAnAppLaterIsANewSession() {
        val out = run(
            screenOn(0.0),
            resume(1.0, "chrome"), pause(10.0, "chrome"),
            resume(10.1, "mail"), pause(20.0, "mail"),
            resume(20.1, "chrome"), pause(30.0, "chrome"),
            screenOff(31.0),
        )
        assertEquals(listOf("chrome", "mail", "chrome"), out.apps().map { it.pkg })
    }

    @Test fun splitScreenGivesOverlappingSessions() {
        val out = run(
            screenOn(0.0),
            resume(1.0, "chrome"), resume(2.0, "notes"),
            pause(50.0, "notes"), pause(60.0, "chrome"),
            screenOff(61.0),
        )
        assertEquals(
            listOf(Interval(s(1), s(60), Kind.APP, "chrome"), Interval(s(2), s(50), Kind.APP, "notes")),
            out.apps(),
        )
    }

    @Test fun screenOffEndsASessionThatWasNeverPaused() {
        val out = run(
            screenOn(0.0), resume(1.0, "video"), screenOff(600.0),
            screenOn(900.0), resume(901.0, "mail"), pause(910.0, "mail"), screenOff(911.0),
        )
        assertEquals(
            listOf(Interval(s(1), s(600), Kind.APP, "video"), Interval(s(901), s(910), Kind.APP, "mail")),
            out.apps(),
        )
        assertEquals(2, out.screens().size)
    }

    @Test fun pauseThatArrivesJustAfterScreenOffIsIgnored() {
        val out = run(
            screenOn(0.0), resume(1.0, "chrome"), screenOff(30.0), pause(30.05, "chrome"),
            screenOn(100.0), resume(100.2, "chrome"), pause(120.0, "chrome"), screenOff(120.1),
        )
        assertEquals(
            listOf(Interval(s(1), s(30), Kind.APP, "chrome"), Interval(s(100.2), s(120), Kind.APP, "chrome")),
            out.apps(),
        )
    }

    @Test fun sameAppAcrossAQuickScreenOffAndOnIsTwoSessions() {
        val out = run(
            screenOn(0.0), resume(1.0, "chrome"), pause(30.0, "chrome"), screenOff(30.1),
            screenOn(31.0), resume(31.2, "chrome"), pause(50.0, "chrome"), screenOff(50.1),
        )
        assertEquals(2, out.apps().size)
        assertEquals(2, out.screens().size)
    }

    @Test fun lockScreenOnlyPickupIsNotUnlocked() {
        val out = run(
            lock(0.0),
            screenOn(10.0), screenOff(15.0),                    // looked at the lock screen
            screenOn(100.0), unlock(102.0), resume(102.1, "chrome"), pause(130.0, "chrome"),
            screenOff(131.0), lock(131.1),
            screenOn(200.0), screenOff(203.0),                  // lock screen again
        )
        assertEquals(listOf(false, true, false), out.screens().map { it.unlocked })
        assertEquals(1, out.apps().size)
    }

    @Test fun screenBackOnBeforeThePhoneLockedCountsAsUnlocked() {
        val out = run(
            lock(0.0), screenOn(10.0), unlock(11.0), resume(11.1, "chrome"), pause(20.0, "chrome"),
            screenOff(20.1),                                    // lock timeout not reached: no "lock" event
            screenOn(23.0), resume(23.1, "chrome"), pause(40.0, "chrome"), screenOff(40.1),
        )
        assertEquals(listOf(true, true), out.screens().map { it.unlocked })
    }

    @Test fun appShownOverTheLockScreenDoesNotCountAsUnlock() {
        val out = run(
            lock(0.0), screenOn(10.0), resume(10.5, "clock", "AlarmRinging"), pause(25.0, "clock", "AlarmRinging"),
            screenOff(26.0),
        )
        assertFalse(out.screens().single().unlocked)
        assertEquals(listOf(Interval(s(10.5), s(25), Kind.APP, "clock")), out.apps())
    }

    @Test fun phoneWithNoLockScreenCountsAsUnlockedWhenAnAppWasUsed() {
        val out = run(
            screenOn(0.0), resume(0.5, "chrome"), pause(20.0, "chrome"), screenOff(21.0),
            screenOn(50.0), screenOff(52.0),
        )
        assertEquals(listOf(true, false), out.screens().map { it.unlocked })
    }

    @Test fun restartEndsWhatWasOpenAndKeepsWhatTheNewBootOpened() {
        // As recorded on Android 17: at start-up Android writes a shutdown event dated at the last
        // moment it was running, then the first events of the new boot, then the start-up event.
        val out = run(
            screenOn(0.0), unlock(1.0), resume(1.0, "chrome"),
            sys(50.0, EventType.DEVICE_SHUTDOWN),
            screenOn(120.0), resume(120.0, "setup"), pause(120.0, "setup"), resume(120.0, "launcher"),
            sys(120.2, EventType.DEVICE_STARTUP),
            pause(200.0, "launcher"), resume(200.1, "mail"), pause(230.0, "mail"),
            screenOff(231.0),
        )
        assertEquals(
            listOf(
                Interval(s(1), s(50), Kind.APP, "chrome"),
                Interval(s(120), s(200), Kind.APP, "launcher"),
                Interval(s(200.1), s(230), Kind.APP, "mail"),
            ),
            out.apps(),
        )
        assertEquals(
            listOf(Interval(s(0), s(50), Kind.SCREEN, unlocked = true), Interval(s(120), s(231), Kind.SCREEN, unlocked = true)),
            out.screens(),
        )
    }

    @Test fun lockStateIsUnknownAfterARestart() {
        val out = run(
            screenOn(0.0), unlock(1.0), resume(1.0, "chrome"),
            sys(50.0, EventType.DEVICE_SHUTDOWN),
            screenOn(120.0), sys(120.2, EventType.DEVICE_STARTUP), screenOff(140.0),   // nothing opened
        )
        assertEquals(listOf(true, false), out.screens().map { it.unlocked })
    }

    @Test fun appKilledWithoutPauseEndsAtItsStopEvent() {
        // As recorded on Android 17 when an app's process is killed while it is in front.
        val out = run(
            screenOn(0.0),
            resume(1.0, "game"), stop(60.0, "game"),
            resume(60.3, "launcher"), pause(70.0, "launcher"), resume(70.2, "mail"), stop(71.0, "launcher"),
            pause(100.0, "mail"), screenOff(101.0),
        )
        assertEquals(
            listOf(
                Interval(s(1), s(60), Kind.APP, "game"),
                Interval(s(60.3), s(70), Kind.APP, "launcher"),
                Interval(s(70.2), s(100), Kind.APP, "mail"),
            ),
            out.apps(),
        )
    }

    @Test fun stopOfTheOldScreenDoesNotEndANewCopyOfTheSameScreen() {
        val out = run(
            screenOn(0.0),
            resume(1.0, "chat", "Thread"), pause(20.0, "chat", "Thread"),
            resume(20.1, "chat", "Thread"),             // a second chat opened from the first
            stop(20.8, "chat", "Thread"),               // the first one goes out of view
            pause(50.0, "chat", "Thread"), stop(50.5, "chat", "Thread"),
            screenOff(51.0),
        )
        assertEquals(listOf(Interval(s(1), s(50), Kind.APP, "chat")), out.apps())
    }

    @Test fun lockScreenLeftOnInTheLogAllNightIsCutShort() {
        // As recorded on a Pixel: screen off, then "on" and "locked" together, then silence
        // until the alarm. No screen-off for the night, no screen-on for the morning.
        val out = run(
            screenOn(0.0), unlock(0.5), resume(1.0, "chrome"), pause(30.0, "chrome"),
            screenOff(31.0),
            screenOn(32.0), lock(32.03),
            resume(20_000.0, "clock", "Alarm"), pause(20_060.0, "clock", "Alarm"),
            unlock(20_061.0), resume(20_061.5, "launcher"), pause(20_070.0, "launcher"),
            screenOff(20_071.0),
        )
        assertEquals(
            listOf(
                Interval(s(0), s(31), Kind.SCREEN, unlocked = true),
                Interval(s(20_000), s(20_071), Kind.SCREEN, unlocked = true),
            ),
            out.screens(),
        )
        assertEquals(listOf("chrome", "clock", "launcher"), out.apps().map { it.pkg })
    }

    @Test fun screenOnRightAfterScreenOffWithNothingDoneIsNotAPickup() {
        // As recorded on a Pixel after most screen-offs: on + locked within a second, off 10 s later.
        val out = run(
            screenOn(0.0), unlock(0.5), resume(1.0, "chrome"), pause(30.0, "chrome"),
            screenOff(31.0), screenOn(32.0), lock(32.03), screenOff(42.0),
            screenOn(100.0), screenOff(108.0),                                  // a real look at the lock screen
        )
        assertEquals(
            listOf(Interval(s(0), s(31), Kind.SCREEN, unlocked = true), Interval(s(100), s(108), Kind.SCREEN, unlocked = false)),
            out.screens(),
        )
    }

    @Test fun screenOnRightAfterScreenOffThatLeadsToUseIsKept() {
        val out = run(
            screenOn(0.0), unlock(0.5), resume(1.0, "chrome"), pause(30.0, "chrome"),
            screenOff(31.0), screenOn(32.0), lock(32.03),
            unlock(33.5), resume(34.0, "clock"), pause(50.0, "clock"), screenOff(51.0),
        )
        assertEquals(
            listOf(Interval(s(0), s(31), Kind.SCREEN, unlocked = true), Interval(s(32), s(51), Kind.SCREEN, unlocked = true)),
            out.screens(),
        )
    }

    @Test fun shortLockScreenLookAndLongUnlockedSilenceAreKept() {
        val out = run(
            lock(0.0),
            screenOn(10.0), screenOff(100.0),                       // 90 s on the lock screen, properly ended
            screenOn(200.0), unlock(201.0), resume(201.5, "video"), // 2 hours of video: no events
            pause(7400.0, "video"), screenOff(7401.0),
        )
        assertEquals(
            listOf(Interval(s(10), s(100), Kind.SCREEN, unlocked = false), Interval(s(200), s(7401), Kind.SCREEN, unlocked = true)),
            out.screens(),
        )
        assertEquals(listOf(Interval(s(201.5), s(7400), Kind.APP, "video")), out.apps())
    }

    @Test fun forgottenLockScreenAtTheEndOfTheLogIsCut() {
        val out = run(screenOn(0.0), lock(0.03), end = s(5000))
        assertEquals(listOf(Interval(s(0), s(10.03), Kind.SCREEN, unlocked = false)), out.screens())
    }

    @Test fun openPeriodsAreCutAtTheEndTime() {
        val out = run(screenOn(0.0), unlock(0.5), resume(1.0, "chrome"), end = s(42))
        assertEquals(listOf(Interval(s(1), s(42), Kind.APP, "chrome")), out.apps())
        assertEquals(listOf(Interval(s(0), s(42), Kind.SCREEN, unlocked = true)), out.screens())
    }

    @Test fun logThatStartsInTheMiddleOfUseIsHandled() {
        // First events are the end of something whose start was not recorded.
        val out = run(
            pause(5.0, "chrome"), resume(5.1, "mail"), pause(30.0, "mail"), screenOff(31.0),
            screenOn(60.0), screenOff(65.0),
        )
        assertEquals(listOf(Interval(s(5.1), s(30), Kind.APP, "mail")), out.apps())
        assertEquals(1, out.screens().size)
    }

    @Test fun subSecondSessionsAreDropped() {
        val out = run(
            screenOn(0.0),
            resume(1.0, "chrome"), pause(10.0, "chrome"),
            resume(10.1, "trampoline"), pause(10.4, "trampoline"),
            resume(13.0, "mail"), pause(20.0, "mail"),
            screenOff(21.0),
        )
        assertEquals(listOf("chrome", "mail"), out.apps().map { it.pkg })
    }

    @Test fun unrelatedEventTypesAreIgnored() {
        val out = run(
            screenOn(0.0), resume(1.0, "chrome"),
            UsageEvent(s(5), 7, "chrome", ""), UsageEvent(s(6), 11, "launcher", ""), UsageEvent(s(7), 19, "music", "Svc"),
            pause(10.0, "chrome"), screenOff(11.0),
        )
        assertEquals(listOf(Interval(s(1), s(10), Kind.APP, "chrome")), out.apps())
    }

    @Test fun sessionAcrossMidnightIsSplit() {
        val late = 14 * 3600 + 50 * 60      // 23:50
        val out = run(
            screenOn(late.toDouble()), unlock(late + 1.0),
            resume(late + 1.0, "video"), pause(late + 1200.0, "video"),   // until 00:10:01
            screenOff(late + 1201.0),
        )
        val days = Sessionizer.splitByDay(out, zone)
        val d1 = LocalDate.of(2026, 12, 15)
        val d2 = LocalDate.of(2026, 12, 16)
        assertEquals(setOf(d1, d2), days.keys)
        val midnight = Sessionizer.startOfDay(d2, zone)
        assertEquals(midnight, days.getValue(d1).first { it.kind == Kind.APP }.end)
        assertEquals(midnight, days.getValue(d2).first { it.kind == Kind.APP }.start)
        assertEquals(s(late + 1200), days.getValue(d2).first { it.kind == Kind.APP }.end)
        assertTrue(days.getValue(d2).first { it.kind == Kind.SCREEN }.unlocked)
        // Nothing lost by the split.
        val total = days.values.flatten().filter { it.kind == Kind.APP }.sumOf { it.end - it.start }
        assertEquals(1199_000L, total)
    }

    @Test fun rawLineRoundTrip() {
        val e = UsageEvent(1765763523123, 1, "com.android.chrome", "org.chromium.chrome.browser.ChromeTabbedActivity")
        assertEquals(e, UsageEvent.fromRawLine(e.toRawLine()))
        assertEquals(UsageEvent(5, 15, "android", ""), UsageEvent.fromRawLine("5,15,android,"))
        assertEquals(null, UsageEvent.fromRawLine("garbage"))
    }
}
