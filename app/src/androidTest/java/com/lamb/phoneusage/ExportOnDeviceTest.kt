package com.lamb.phoneusage

import android.os.Environment
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lamb.phoneusage.core.DayCsv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate

/**
 * Runs on a phone or emulator: `./gradlew connectedDebugAndroidTest`.
 * Grant usage access first: `adb shell appops set com.lamb.phoneusage GET_USAGE_STATS allow`.
 */
@RunWith(AndroidJUnit4::class)
class ExportOnDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    @Test fun saveToDownloadsMakesOneFileAndASecondSaveReplacesIt() {
        val stem = "phone-usage-test-${System.currentTimeMillis()}"
        val store = ExportStore(context)
        store.saveToDownloads("$stem.csv", "first\n".toByteArray())
        store.saveToDownloads("$stem.csv", "second,longer\n".toByteArray())
        store.saveToDownloads("$stem.csv", "3\n".toByteArray())

        val files = downloads.listFiles { f -> f.name.startsWith(stem) }!!
        assertEquals(listOf("$stem.csv"), files.map { it.name })
        assertEquals("3\n", files.single().readText())
        files.single().delete()
    }

    @Test fun dayExportAndRawExportAreBuiltAndCanBeHandedToAnotherApp() {
        assumeTrue("usage access is not granted", Harvester.hasUsageAccess(context))
        assertTrue(Harvester.run(context) is Harvester.Outcome.Done)
        val today = LocalDate.now()

        val week = Harvester.shareFile(context, today.minusDays(6), today)
        assertEquals(DayCsv.rangeFileName(today.minusDays(6), today), week.name)
        val weekLines = week.readLines()
        assertEquals(DayCsv.HEADER, weekLines.first())
        assertTrue("no rows", weekLines.size > 1)
        assertTrue(weekLines.drop(1).all { it.split(',').size >= 7 })
        assertEquals("content", FileProvider.getUriForFile(context, "${context.packageName}.share", week).scheme)

        val raw = Harvester.rawShareFile(context, today.minusDays(6), today)
        val rawLines = raw.readLines()
        assertEquals("time,type,type_name,package,class", rawLines.first())
        assertTrue("no raw events", rawLines.size > 1)
        assertTrue(rawLines.drop(1).all { it.split(',').size == 5 })
        assertTrue(rawLines.any { it.contains(",ACTIVITY_RESUMED,") })
    }
}
