package com.lamb.phoneusage

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.lamb.phoneusage.core.DaySummary
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/** The only screen: recording status, today's figures, and the export buttons. */
class MainActivity : Activity() {

    private val background = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private lateinit var statusText: TextView
    private lateinit var todayText: TextView
    private val exportButtons = ArrayList<Button>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Schedule.ensure(this)
        setContentView(buildScreen())
    }

    override fun onResume() {
        super.onResume()
        runAndRefresh()
    }

    override fun onDestroy() {
        background.shutdown()
        super.onDestroy()
    }

    // ---- screen -------------------------------------------------------------------------

    private fun buildScreen(): View {
        val pad = dp(20)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun heading(text: String) = TextView(this).apply {
            this.text = text
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = true
            alpha = 0.7f
            setPadding(0, dp(24), 0, dp(6))
        }.also { column.addView(it) }

        fun body() = TextView(this).apply {
            textSize = 15f
            setLineSpacing(dp(3).toFloat(), 1f)
            setTextIsSelectable(true)
        }.also { column.addView(it) }

        fun button(text: String, onClick: () -> Unit) = Button(this).apply {
            this.text = text
            isAllCaps = false
            setOnClickListener { onClick() }
        }.also { column.addView(it) }

        column.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
        })

        heading("Status")
        statusText = body()

        heading("Today so far")
        todayText = body()

        heading("Send to Claude Duet")
        body().text = "Each button asks: save the file to Downloads, or send it to an app. " +
            "Day files are also kept in ${ExportStore.FOLDER} on this phone."
        val today = { LocalDate.now() }
        exportButtons += button("Export today") { export(today(), today()) }
        exportButtons += button("Export yesterday") { export(today().minusDays(1), today().minusDays(1)) }
        exportButtons += button("Export last 7 days (one file)") { export(today().minusDays(6), today()) }

        heading("Maintenance")
        button("Run now") { runAndRefresh(announce = true) }
        exportButtons += button("Export raw log, last 7 days (for checking)") { export(today().minusDays(6), today(), raw = true) }
        button("Open usage-access settings") { openUsageAccessSettings() }
        button("Stop Android from pausing this app") { openPauseSettings() }

        val scroll = ScrollView(this).apply { addView(column) }
        // The app draws behind the status and navigation bars; keep the content clear of them.
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        scroll.clipToPadding = false
        return scroll
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---- actions ------------------------------------------------------------------------

    /** Does a recording run in the background, then shows the new status. */
    private fun runAndRefresh(announce: Boolean = false) {
        statusText.text = "Reading the usage log…"
        background.execute {
            val message = try {
                when (val outcome = Harvester.run(this)) {
                    is Harvester.Outcome.NoAccess -> "Usage access is not granted yet."
                    is Harvester.Outcome.Done ->
                        "Done: ${outcome.eventsRead} events read, ${outcome.daysWritten.size} day files up to date."
                }
            } catch (e: Exception) {
                Harvester.recordError(this, e)
                "Run failed: ${e.message}"
            }
            val status = describeStatus()
            val todayFigures = describeToday()
            main.post {
                if (isDestroyed) return@post
                statusText.text = status
                todayText.text = todayFigures
                if (announce) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Builds the file, then asks where it should go: the Downloads folder or another app. */
    private fun export(first: LocalDate, last: LocalDate, raw: Boolean = false) {
        if (!Harvester.hasUsageAccess(this)) {
            Toast.makeText(this, "Grant usage access first.", Toast.LENGTH_LONG).show()
            return
        }
        exportButtons.forEach { it.isEnabled = false }
        background.execute {
            val result = runCatching {
                Harvester.run(this)             // so the file is current to this minute
                if (raw) Harvester.rawShareFile(this, first, last) else Harvester.shareFile(this, first, last)
            }
            main.post {
                if (isDestroyed) return@post
                exportButtons.forEach { it.isEnabled = true }
                val file = result.getOrElse {
                    Toast.makeText(this, "Could not build the file: ${it.message}", Toast.LENGTH_LONG).show()
                    return@post
                }
                AlertDialog.Builder(this)
                    .setTitle(file.name)
                    .setItems(arrayOf("Save to Downloads", "Send to an app…")) { _, which ->
                        if (which == 0) saveToDownloads(file) else sendToApp(file)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }

    private fun saveToDownloads(file: File) {
        background.execute {
            val result = runCatching { ExportStore(this).saveToDownloads(file.name, file.readBytes()) }
            main.post {
                if (isDestroyed) return@post
                val message = if (result.isSuccess) {
                    "Saved in Downloads: ${file.name}"
                } else {
                    "Could not save: ${result.exceptionOrNull()?.message}"
                }
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun sendToApp(file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.share", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            // "Any type": the share sheet then lists every app that takes files. With "text/csv"
            // it listed only the apps that name CSV, and assistant apps were missing.
            type = "*/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Send ${file.name}"))
    }

    private fun openUsageAccessSettings() {
        val direct = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.fromParts("package", packageName, null))
        try {
            startActivity(direct)
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
    }

    private fun openPauseSettings() {
        val pkg = Uri.fromParts("package", packageName, null)
        val intent = if (Build.VERSION.SDK_INT >= 30) {
            Intent(Intent.ACTION_AUTO_REVOKE_PERMISSIONS, pkg)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        }
        try {
            startActivity(intent)
            Toast.makeText(this, "Turn OFF \"Pause app activity if unused\".", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg))
        }
    }

    // ---- texts (called on the background thread) -----------------------------------------

    private fun describeStatus(): String {
        val lines = ArrayList<String>()
        val access = Harvester.hasUsageAccess(this)
        lines += if (access) {
            "Usage access: granted"
        } else {
            "Usage access: NOT GRANTED. Nothing is recorded. Use \"Open usage-access settings\" below."
        }

        val last = Harvester.lastGoodRun(this)
        lines += if (last == 0L) {
            "Last run: never"
        } else {
            "Last run: ${time(last)} (${Harvester.lastEventCount(this)} events read)"
        }
        Harvester.lastError(this)?.let { lines += "Last error: $it" }

        val days = RawStore(this).days()
        lines += if (days.isEmpty()) {
            "Saved days: none yet"
        } else {
            "Saved days: ${days.first()} to ${days.last()} (${days.size} days)"
        }

        val next = Schedule.nextRun(this)
        lines += if (next == null) "Next automatic run: not scheduled" else "Next automatic run: about ${time(next)}"

        if (Build.VERSION.SDK_INT >= 30) {
            lines += if (packageManager.isAutoRevokeWhitelisted) {
                "Pausing when unused: off (good)"
            } else {
                "Pausing when unused: ON. Android may stop the recorder if you do not open it for months. " +
                    "Use \"Stop Android from pausing this app\" below."
            }
        }
        return lines.joinToString("\n")
    }

    private fun describeToday(): String {
        if (!Harvester.hasUsageAccess(this)) return "No data."
        val summary = DaySummary.of(Harvester.day(this, LocalDate.now()))
        val labels = Labels(this)
        val lines = ArrayList<String>()
        lines += "Pickups: ${summary.pickups} (${summary.unlocks} unlocked)"
        lines += "Screen on: ${duration(summary.screenSeconds)}"
        if (summary.topApps.isNotEmpty()) {
            lines += ""
            for ((pkg, seconds) in summary.topApps) lines += "${duration(seconds)}  ${labels.of(pkg)}"
        }
        return lines.joinToString("\n")
    }

    private fun time(ts: Long): String = TIME.format(Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()))

    private fun duration(seconds: Long): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        return when {
            h > 0 -> "$h h $m min"
            m > 0 -> "$m min"
            else -> "$seconds s"
        }
    }

    private companion object {
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    }
}
