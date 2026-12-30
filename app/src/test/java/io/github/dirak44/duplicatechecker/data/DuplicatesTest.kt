package io.github.dirak44.duplicatechecker.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicatesTest {
    private fun item(id: Long, size: Long = 10, time: Long = id, area: Area = Area.PHONE, name: String = "$id.jpg") =
        MediaItem("k$id", name, size, time, "", area, Kind.PHOTO, id)

    private fun scan(items: List<MediaItem>, hash: (MediaItem) -> String?) =
        runBlocking { findDuplicates(items, { item, _ -> hash(item) }) { _, _ -> } }

    @Test
    fun `gleiche Groesse aber anderer Inhalt ist kein Duplikat`() {
        assertTrue(scan(listOf(item(1), item(2))) { it.key }.groups.isEmpty())
    }

    @Test
    fun `gleicher Inhalt wird gruppiert und das aelteste zuerst behalten`() {
        val result = scan(listOf(item(1, time = 300), item(2, time = 100), item(3, time = 0))) { "x" }
        assertEquals(listOf("k2", "k1", "k3"), result.groups.single().items.map { it.key })
        assertEquals(setOf("k1", "k3"), defaultSelection(result.groups))
    }

    @Test
    fun `verschiedene Bereiche werden nie verglichen`() {
        assertTrue(scan(listOf(item(1), item(2, area = Area.NAS_TEAM))) { "x" }.groups.isEmpty())
    }

    @Test
    fun `nicht lesbare Dateien werden gezaehlt statt vorgeschlagen`() {
        val result = scan(listOf(item(1), item(2), item(3))) { if (it.id == 3L) null else "x" }
        assertEquals(1, result.unchecked)
        assertEquals(2, result.groups.single().items.size)
    }

    @Test
    fun `nur Dateien mit gleicher Groesse werden gelesen`() {
        val read = mutableListOf<Long>()
        scan(listOf(item(1), item(2), item(3, size = 99))) { read += it.id; "x" }
        assertEquals(setOf(1L, 2L), read.toSet())
    }

    @Test
    fun `die letzte Datei einer Gruppe laesst sich nicht auswaehlen`() {
        val groups = listOf(DuplicateGroup("x", listOf(item(1), item(2))))
        assertEquals(setOf("k2"), toggle(groups, setOf("k2"), "k1"))
        assertEquals(setOf("k1"), toggle(groups, emptySet(), "k1"))
    }

    @Test
    fun `ohne verbleibende Kopie wird nichts geloescht`() {
        val groups = listOf(DuplicateGroup("x", listOf(item(1), item(2), item(3))))
        val selected = setOf("k2", "k3")
        assertEquals(listOf("k2", "k3"), safeToDelete(groups, selected, listOf(item(1), item(2), item(3))).map { it.key })
        assertTrue(safeToDelete(groups, selected, listOf(item(2), item(3))).isEmpty())
        assertTrue(safeToDelete(groups, selected, listOf(item(1, size = 5), item(2), item(3))).isEmpty())
        assertTrue(safeToDelete(groups, selected, listOf(item(1, time = 5), item(2), item(3))).isEmpty())
    }

    @Test
    fun `abgeschnittener Inhalt ergibt keinen Hash`() = runBlocking {
        assertNull("abc".byteInputStream().checksum(4))
        assertNull("abc".byteInputStream().checksum(2))
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            "abc".byteInputStream().checksum(3),
        )
    }
}
