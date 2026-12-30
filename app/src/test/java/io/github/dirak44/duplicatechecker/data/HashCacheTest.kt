package io.github.dirak44.duplicatechecker.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HashCacheTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `Pruefsummen ueberleben einen Neustart und eine halb geschriebene Zeile`() {
        val file = File(folder.root, "hashes.txt")
        HashCache(file).put("a", "1".repeat(64))
        file.appendText("\nabgebroch")
        HashCache(file).put("b", "2".repeat(64))

        val reopened = HashCache(file)
        assertEquals("1".repeat(64), reopened.get("a"))
        assertEquals("2".repeat(64), reopened.get("b"))
        assertNull(reopened.get("c"))
    }
}
