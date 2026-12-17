package com.lamb.phoneusage

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore

/**
 * Writes the day files into the public folder Documents/PhoneUsage.
 *
 * Android lets an app overwrite only the files it created, and forgets who created a file when
 * the app is uninstalled or its data is cleared. After that, a file of the same name is saved by
 * Android as "name (1).csv". The address of every file this app creates is therefore remembered,
 * so that such a copy is made once and then reused, not made again on every run.
 */
class ExportStore(private val context: Context) {

    private val resolver get() = context.contentResolver
    private val collection: Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val known = context.getSharedPreferences("exports", Context.MODE_PRIVATE)

    /** Creates a day file in Documents/PhoneUsage, or replaces its content. */
    fun write(name: String, content: String) = write(DAY_FILES_DIR, name, content.toByteArray(Charsets.UTF_8))

    /** Puts a file into the phone's Downloads folder, replacing an earlier save of the same name. */
    fun saveToDownloads(name: String, bytes: ByteArray) = write(DOWNLOADS_DIR, name, bytes)

    /** Creates the file, or replaces its content. Does nothing when the content is already the same. */
    private fun write(dir: String, name: String, bytes: ByteArray) {
        // Day files keep the plain name as their key, as in version 1.0.
        val key = if (dir == DAY_FILES_DIR) name else dir + name
        for (existing in listOfNotNull(known.getString(key, null)?.let(Uri::parse), find(dir, name)).distinct()) {
            try {
                val old = resolver.openInputStream(existing)?.use { it.readBytes() }
                if (old == null || !old.contentEquals(bytes)) {
                    resolver.openOutputStream(existing, "wt")!!.use { it.write(bytes) }
                }
                known.edit().putString(key, existing.toString()).apply()
                return
            } catch (e: Exception) {
                // The file is gone, or is no longer ours: forget this entry and try the next way.
                runCatching { resolver.delete(existing, null, null) }
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
            put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
        }
        val uri = resolver.insert(collection, values) ?: throw java.io.IOException("cannot create $name")
        resolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
        known.edit().putString(key, uri.toString()).apply()
    }

    private fun find(dir: String, name: String): Uri? {
        val where = "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?"
        resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID), where, arrayOf(dir, name), null)
            ?.use { c -> if (c.moveToFirst()) return ContentUris.withAppendedId(collection, c.getLong(0)) }
        return null
    }

    companion object {
        const val FOLDER = "Documents/PhoneUsage"
        private val DAY_FILES_DIR = Environment.DIRECTORY_DOCUMENTS + "/PhoneUsage/"
        private val DOWNLOADS_DIR = Environment.DIRECTORY_DOWNLOADS + "/"
    }
}
