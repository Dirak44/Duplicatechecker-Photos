package io.github.dirak44.duplicatechecker.data

import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.coroutines.coroutineContext

enum class Kind { PHOTO, VIDEO, FILE }

/** Dateien aus verschiedenen Bereichen werden nie miteinander verglichen, z. B. privat gegen geteilt. */
enum class Area { PHONE, PHONE_FILES, NAS_PERSONAL, NAS_TEAM, NAS_FILES }

/** Eine Datei, egal ob vom Handy oder vom NAS. */
data class MediaItem(
    val key: String,
    val name: String,
    val size: Long,
    /** Aufnahme- oder Änderungszeit in Millisekunden, 0 wenn unbekannt. */
    val time: Long,
    val dateText: String,
    val area: Area,
    val kind: Kind,
    val id: Long,
    val thumbId: Long = id,
    val thumbKey: String = "",
    /** Ordner in Synology Photos, 0 wenn unbekannt. */
    val folderId: Long = 0,
    /** Lesbarer Ordner, nur bei Dateien. */
    val folder: String = "",
    /** Ändert sich mit jeder Änderung auf dem Handy. */
    val generation: Long = 0,
)

/** Lauter inhaltlich identische Dateien. Die erste ist die älteste und wird vorgeschlagen zum Behalten. */
data class DuplicateGroup(val hash: String, val items: List<MediaItem>)

/**
 * @property unchecked Dateien mit gleicher Grösse, deren Inhalt sich nicht lesen liess.
 * @property skippedFolders Ordner, die sich nicht öffnen liessen.
 */
data class ScanResult(
    val total: Int,
    val groups: List<DuplicateGroup>,
    val unchecked: Int,
    val skippedFolders: Int = 0,
)

/**
 * Sucht Dateien mit exakt gleichem Inhalt. Nur Dateien gleicher Grösse werden ganz gelesen.
 * [hash] bekommt auch alle Dateien gleicher Grösse, damit es für sie dasselbe Verfahren wählen kann.
 * Es liefert null, wenn der Inhalt nicht sicher gelesen werden konnte.
 */
suspend fun findDuplicates(
    items: List<MediaItem>,
    hash: suspend (item: MediaItem, sameSize: List<MediaItem>) -> String?,
    onProgress: (done: Long, total: Long) -> Unit,
): ScanResult = coroutineScope {
    val candidates = items.filter { it.size > 0 }
        .groupBy { it.area to it.size }
        .values.filter { it.size > 1 }
    val totalBytes = candidates.sumOf { same -> same.sumOf { it.size } }
    val doneBytes = AtomicLong()
    onProgress(0, totalBytes)

    val limit = Semaphore(PARALLEL_READS)
    val hashed = candidates.flatMap { same ->
        same.map { item ->
            async {
                val value = limit.withPermit { hash(item, same) }
                onProgress(doneBytes.addAndGet(item.size), totalBytes)
                item to value
            }
        }
    }.awaitAll()

    val groups = hashed.filter { it.second != null }
        .groupBy({ it.first.area to it.second!! }, { it.first })
        .filterValues { it.size > 1 }
        .map { (key, group) -> DuplicateGroup(key.second, group.sortedWith(keepOrder)) }
        .sortedByDescending { group -> group.items.drop(1).sumOf { it.size } }
    ScanResult(items.size, groups, hashed.count { it.second == null })
}

/** Ältestes Original zuerst. Unbekannte Zeiten ans Ende, bei Gleichstand der kürzere Name («IMG.jpg» vor «IMG (1).jpg»). */
private val keepOrder = compareBy<MediaItem>(
    { if (it.time > 0) it.time else Long.MAX_VALUE },
    { it.name.length },
    { it.id },
    { it.key },
)

private const val PARALLEL_READS = 4

/** Vorauswahl: alles ausser der jeweils ersten Datei. */
fun defaultSelection(groups: List<DuplicateGroup>): Set<String> =
    groups.flatMapTo(mutableSetOf()) { group -> group.items.drop(1).map { it.key } }

/** Schaltet eine Datei um. Die letzte verbleibende Datei einer Gruppe lässt sich nie auswählen. */
fun toggle(groups: List<DuplicateGroup>, selected: Set<String>, key: String): Set<String> {
    if (key in selected) return selected - key
    val group = groups.firstOrNull { g -> g.items.any { it.key == key } } ?: return selected
    val kept = group.items.count { it.key !in selected }
    return if (kept > 1) selected + key else selected
}

/** Entfernt gelöschte Dateien aus dem Ergebnis; Gruppen mit nur noch einer Datei verschwinden. */
fun ScanResult.without(deleted: Set<String>): ScanResult = copy(
    total = total - deleted.size,
    groups = groups
        .map { group -> group.copy(items = group.items.filter { it.key !in deleted }) }
        .filter { it.items.size > 1 },
)

/**
 * Letzte Prüfung vor dem Löschen: Es bleiben nur Dateien übrig, die es noch unverändert gibt
 * und von denen noch mindestens eine nicht ausgewählte Kopie existiert.
 */
fun safeToDelete(
    groups: List<DuplicateGroup>,
    selected: Set<String>,
    current: List<MediaItem>,
): List<MediaItem> {
    val now = current.associateBy { it.key }
    return groups.flatMap { group ->
        val present = group.items.filter { now[it.key]?.sameContentAs(it) == true }
        val (delete, keep) = present.partition { it.key in selected }
        if (keep.isEmpty()) emptyList() else delete
    }
}

private fun MediaItem.sameContentAs(other: MediaItem) =
    size == other.size && time == other.time && thumbKey == other.thumbKey

/** Prüfsumme des Stroms, oder null, wenn die Länge nicht zur erwarteten Grösse passt. */
suspend fun InputStream.checksum(expectedSize: Long, algorithm: String = "SHA-256"): String? {
    val digest = MessageDigest.getInstance(algorithm)
    val buffer = ByteArray(256 * 1024)
    var length = 0L
    while (true) {
        coroutineContext.ensureActive()
        val read = read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
        length += read
        if (length > expectedSize) return null
    }
    return if (length == expectedSize) digest.digest().toHex() else null
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
