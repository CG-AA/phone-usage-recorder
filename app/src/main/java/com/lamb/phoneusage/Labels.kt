package com.lamb.phoneusage

import android.content.Context
import java.io.File

/**
 * Display names of apps ("Chrome" for com.android.chrome). Names are remembered in a small
 * file so that an app keeps its name in the exports after it is uninstalled.
 */
class Labels(private val context: Context) {

    private val file = File(context.filesDir, "labels.tsv")
    private val known = HashMap<String, String>()
    private var dirty = false

    init {
        if (file.exists()) {
            file.forEachLine { line ->
                val i = line.indexOf('\t')
                if (i > 0) known[line.substring(0, i)] = line.substring(i + 1)
            }
        }
    }

    /** Looks up the current names of [packages] and remembers them. */
    fun refresh(packages: Collection<String>) {
        val pm = context.packageManager
        for (pkg in packages) {
            val label = try {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                    .replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()
            } catch (e: Exception) {
                continue    // not installed any more, or not visible to this app
            }
            if (label.isNotEmpty() && known[pkg] != label) {
                known[pkg] = label
                dirty = true
            }
        }
        if (dirty) {
            file.writeText(known.entries.sortedBy { it.key }.joinToString("") { "${it.key}\t${it.value}\n" })
            dirty = false
        }
    }

    /** The app's name, or its package name when no name is known. */
    fun of(pkg: String): String = known[pkg] ?: pkg
}
