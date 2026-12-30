package io.github.dirak44.duplicatechecker.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import io.github.dirak44.duplicatechecker.R
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Dokumente, Musik, Archive und alle anderen Dateien auf dem Handy ausser Fotos und Videos. */
class PhoneFiles(context: Context) {
    private val resolver = context.contentResolver

    suspend fun list(): List<MediaItem> = withContext(Dispatchers.IO) {
        val columns = arrayOf(
            FileColumns._ID,
            FileColumns.DISPLAY_NAME,
            FileColumns.SIZE,
            FileColumns.DATE_MODIFIED,
            FileColumns.GENERATION_MODIFIED,
            FileColumns.RELATIVE_PATH,
        )
        // Ordner haben keinen MIME-Typ.
        val filter = "${FileColumns.MIME_TYPE} IS NOT NULL AND ${FileColumns.MEDIA_TYPE} NOT IN " +
            "(${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})"
        val format = DateFormat.getDateInstance(DateFormat.MEDIUM)
        val cursor = resolver.query(COLLECTION, columns, filter, null, null) ?: throw UserError(R.string.gallery_error)
        cursor.use {
            buildList {
                while (it.moveToNext()) {
                    val id = it.getLong(0)
                    val name = it.getString(1).orEmpty()
                    val folder = it.getString(5).orEmpty().trim('/')
                    if (!isUserFile(folder, name)) continue
                    val time = it.getLong(3) * 1000
                    add(
                        MediaItem(
                            key = "f$id",
                            name = name,
                            size = it.getLong(2),
                            time = time,
                            dateText = format.format(Date(time)),
                            area = Area.PHONE_FILES,
                            kind = Kind.FILE,
                            id = id,
                            folder = "/$folder",
                            generation = it.getLong(4),
                        ),
                    )
                }
            }
        }
    }

    suspend fun hash(item: MediaItem): String? = withContext(Dispatchers.IO) {
        try {
            resolver.openInputStream(item.uri)?.use { it.checksum(item.size) }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    /** Legt die Dateien für 30 Tage in den Papierkorb und liefert nur, was danach wirklich weg ist. */
    suspend fun trash(items: List<MediaItem>): Set<String> = withContext(Dispatchers.IO) {
        val trashed = ContentValues().apply { put(FileColumns.IS_TRASHED, 1) }
        for (item in items) {
            try {
                resolver.update(item.uri, trashed, null)
            } catch (_: RuntimeException) {
                // Der Medienspeicher meldet Fehler je nach Android-Version verschieden. Gezählt wird unten.
            }
        }
        val left = list().mapTo(mutableSetOf()) { it.key }
        items.map { it.key }.filterTo(mutableSetOf()) { it !in left }
    }

    private val MediaItem.uri: Uri get() = ContentUris.withAppendedId(COLLECTION, id)

    companion object {
        private val COLLECTION = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

        fun hasAccess() = Environment.isExternalStorageManager()
    }
}

/** Versteckte Dateien und der Ordner «Android» gehören anderen Apps, etwa WhatsApp-Sicherungen. */
internal fun isUserFile(folder: String, name: String): Boolean {
    val parts = folder.split('/') + name
    return parts.first() != "Android" && parts.none { it.startsWith(".") }
}
