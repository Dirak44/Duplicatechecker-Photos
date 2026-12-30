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

/** Ein Foto oder Video, egal ob vom Handy oder vom NAS. */
data class MediaItem(
    val key: String,
    val name: String,
    val size: Long,
    /** Aufnahmezeit in Millisekunden, 0 wenn unbekannt. */
    val time: Long,
    val dateText: String,
    /** Nur Dateien im selben Bereich gelten als Duplikate, z. B. nicht privat gegen geteilt. */
    val area: String,
    val isVideo: Boolean,
    val id: Long,
    val thumbId: Long = id,
    val thumbKey: String = "",
)

/** Lauter inhaltlich identische Dateien. Die erste ist die älteste und wird vorgeschlagen zum Behalten. */
data class DuplicateGroup(val hash: String, val items: List<MediaItem>)

/** [unchecked]: Dateien mit gleicher Grösse, deren Inhalt sich nicht lesen liess. */
data class ScanResult(val total: Int, val groups: List<DuplicateGroup>, val unchecked: Int)

/**
 * Sucht Dateien mit exakt gleichem Inhalt. Nur Dateien gleicher Grösse werden ganz gelesen.
 * [hash] liefert null, wenn der Inhalt nicht sicher gelesen werden konnte.
 */
suspend fun findDuplicates(
    items: List<MediaItem>,
    hash: suspend (MediaItem) -> String?,
    onProgress: (done: Long, total: Long) -> Unit,
): ScanResult = coroutineScope {
    val candidates = items.filter { it.size > 0 }
        .groupBy { it.area to it.size }
        .values.filter { it.size > 1 }
        .flatten()
    val totalBytes = candidates.sumOf { it.size }
    val doneBytes = AtomicLong()
    onProgress(0, totalBytes)

    val limit = Semaphore(PARALLEL_READS)
    val hashed = candidates.map { item ->
        async {
            val value = limit.withPermit { hash(item) }
            onProgress(doneBytes.addAndGet(item.size), totalBytes)
            item to value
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
)

private const val PARALLEL_READS = 3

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
        val present = group.items.filter { now[it.key]?.size == it.size }
        val (delete, keep) = present.partition { it.key in selected }
        if (keep.isEmpty()) emptyList() else delete
    }
}

/** SHA-256 des Stroms, oder null, wenn die Länge nicht zur erwarteten Grösse passt. */
suspend fun InputStream.sha256(expectedSize: Long): String? {
    val digest = MessageDigest.getInstance("SHA-256")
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
