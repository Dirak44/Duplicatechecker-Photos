package io.github.dirak44.duplicatechecker.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class SynologyTest {
    @Test
    fun `Adresse wird ergaenzt`() {
        assertEquals("https://192.168.0.10:5001", parseNasAddress(" 192.168.0.10/ "))
        assertEquals("https://nas.local:5443", parseNasAddress("nas.local:5443"))
        assertEquals("https://foto.example.ch:443", parseNasAddress("https://foto.example.ch"))
    }

    @Test
    fun `unsichere und ungueltige Adressen werden abgelehnt`() {
        for (bad in listOf("", "http://192.168.0.10", "ftp://nas", "a b", "https://user@nas")) {
            assertThrows(bad, UserError::class.java) { parseNasAddress(bad) }
        }
    }

    @Test
    fun `Eintrag wird gelesen`() {
        val json = JSONObject(
            """{"id":7,"filename":"a.jpg","filesize":123,"time":60,"type":"photo",
               "additional":{"thumbnail":{"unit_id":9,"cache_key":"9_1"}}}""",
        )
        val item = Synology.parseItem(json, Synology.Space.TEAM)
        assertEquals("t7", item.key)
        assertEquals(9L, item.thumbId)
        assertEquals(60_000L, item.time)
    }

    @Test
    fun `Dateien aus File Station werden gelesen und Systemordner uebergangen`() {
        fun parse(name: String, folder: Boolean) = Synology.parseFile(
            JSONObject(
                """{"path":"/data/$name","name":"$name","isdir":$folder,
                   "additional":{"size":5,"time":{"mtime":60},"real_path":"/volume1/data/$name"}}""",
            ),
        )
        val file = parse("a.pdf", false).item!!
        assertEquals("/data/a.pdf", file.key)
        assertEquals("/data", file.folder)
        assertEquals(60_000L, file.time)
        assertEquals("/data/b", parse("b", true).subfolder)
        assertNull(parse("#recycle", true).subfolder)
        assertNull(parse("@eaDir", true).subfolder)
        assertNull(parse(".DS_Store", false).item)
    }

    @Test
    fun `Fehler werden unterschieden`() {
        assertThrows(SessionExpired::class.java) {
            Synology.parseResponse("""{"success":false,"error":{"code":119}}""")
        }
        val error = assertThrows(SynologyError::class.java) {
            Synology.parseResponse("""{"success":false,"error":{"code":400}}""")
        }
        assertEquals(400, error.code)
    }
}
