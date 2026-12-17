package com.lamb.phoneusage

import android.content.Context
import com.lamb.phoneusage.core.UsageEvent
import java.io.File
import java.time.LocalDate
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The safety copy: every event Android reported, one gzip file per day, in the app's
 * private storage. The day files in Documents can always be rebuilt from it.
 */
class RawStore(context: Context) {

    private val dir = File(context.filesDir, "raw").apply { mkdirs() }

    private fun file(day: LocalDate) = File(dir, "events-$day.csv.gz")

    fun read(day: LocalDate): List<UsageEvent> {
        val f = file(day)
        if (!f.exists()) return emptyList()
        return GZIPInputStream(f.inputStream()).bufferedReader().useLines { lines ->
            lines.mapNotNull { UsageEvent.fromRawLine(it) }.toList()
        }
    }

    /** What is stored for [day], or null if there is no file for it. */
    fun readOrNull(day: LocalDate): List<UsageEvent>? = if (file(day).exists()) read(day) else null

    /** Replaces the stored events of [day]. */
    fun write(day: LocalDate, events: List<UsageEvent>) {
        val tmp = File(dir, "events-$day.csv.gz.tmp")
        GZIPOutputStream(tmp.outputStream()).bufferedWriter().use { w ->
            for (e in events) {
                w.write(e.toRawLine())
                w.write("\n")
            }
        }
        if (!tmp.renameTo(file(day))) throw java.io.IOException("cannot replace ${file(day)}")
    }

    /** The days that have a raw file, oldest first. */
    fun days(): List<LocalDate> =
        (dir.list() ?: emptyArray())
            .mapNotNull { NAME.matchEntire(it)?.groupValues?.get(1) }
            .mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }
            .sorted()

    private companion object {
        val NAME = Regex("""events-(\d{4}-\d{2}-\d{2})\.csv\.gz""")
    }
}
