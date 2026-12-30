package io.github.dirak44.duplicatechecker.data

import android.Manifest
import android.app.PendingIntent
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import io.github.dirak44.duplicatechecker.R
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Fotos und Videos, die auf dem Handy selbst liegen. */
class PhoneGallery(private val context: Context) {
    private val resolver = context.contentResolver

    suspend fun list(): List<MediaItem> = withContext(Dispatchers.IO) {
        query(IMAGES, Kind.PHOTO) + query(VIDEOS, Kind.VIDEO)
    }

    private fun query(collection: Uri, kind: Kind): List<MediaItem> {
        val columns = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.GENERATION_MODIFIED,
        )
        val format = DateFormat.getDateInstance(DateFormat.MEDIUM)
        val cursor = resolver.query(collection, columns, null, null, null)
            ?: throw UserError(R.string.gallery_error)
        return cursor.use {
            buildList {
                while (it.moveToNext()) {
                    val id = it.getLong(0)
                    val time = it.getLong(3).takeIf { t -> t > 0 } ?: (it.getLong(4) * 1000)
                    add(
                        MediaItem(
                            key = "${if (kind == Kind.VIDEO) "v" else "i"}$id",
                            name = it.getString(1).orEmpty(),
                            size = it.getLong(2),
                            time = time,
                            dateText = format.format(Date(time)),
                            area = Area.PHONE,
                            kind = kind,
                            id = id,
                            generation = it.getLong(5),
                        ),
                    )
                }
            }
        }
    }

    suspend fun hash(item: MediaItem): String? = withContext(Dispatchers.IO) {
        try {
            resolver.openInputStream(originalUri(item))?.use { it.checksum(item.size) }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    /** Ohne diese Erlaubnis entfernt Android den Aufnahmeort beim Lesen, die Prüfsumme ist dann eine andere. */
    val readsLocation: Boolean
        get() = context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** Mit Aufnahmeort lesen, falls erlaubt. Sonst wären Dateien gleich, die sich nur im Ort unterscheiden. */
    private fun originalUri(item: MediaItem): Uri =
        if (readsLocation && item.kind == Kind.PHOTO) MediaStore.setRequireOriginal(item.uri) else item.uri

    suspend fun thumbnail(item: MediaItem): Bitmap? = withContext(Dispatchers.IO) {
        try {
            resolver.loadThumbnail(item.uri, Size(320, 320), null)
        } catch (_: IOException) {
            null
        }
    }

    /** Android fragt selbst nach und legt die Dateien für 30 Tage in den Papierkorb. */
    fun trashRequest(items: List<MediaItem>): PendingIntent =
        MediaStore.createTrashRequest(resolver, items.map { it.uri }, true)

    private val MediaItem.uri: Uri
        get() = ContentUris.withAppendedId(if (kind == Kind.VIDEO) VIDEOS else IMAGES, id)

    companion object {
        private val IMAGES = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        private val VIDEOS = MediaStore.Video.Media.EXTERNAL_CONTENT_URI

        /** Mehr Dateien pro Anfrage lehnt Android ab. */
        const val MAX_TRASH = 2000

        fun permissions(): Array<String> = when {
            Build.VERSION.SDK_INT >= 34 -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                Manifest.permission.ACCESS_MEDIA_LOCATION,
            )
            Build.VERSION.SDK_INT == 33 -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.ACCESS_MEDIA_LOCATION,
            )
            else -> arrayOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.ACCESS_MEDIA_LOCATION,
            )
        }

        /** Nur mit vollem Zugriff kann die App wirklich alles scannen. */
        fun hasFullAccess(context: Context): Boolean {
            val needed = if (Build.VERSION.SDK_INT >= 33) {
                listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
            } else {
                listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            return needed.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        }
    }
}
