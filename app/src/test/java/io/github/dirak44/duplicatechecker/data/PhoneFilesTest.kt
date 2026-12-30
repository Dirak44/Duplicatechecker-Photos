package io.github.dirak44.duplicatechecker.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneFilesTest {
    @Test
    fun `Dateien anderer Apps und versteckte Dateien bleiben aussen vor`() {
        assertTrue(isUserFile("", "a.pdf"))
        assertTrue(isUserFile("Download/Android", "a.pdf"))
        assertFalse(isUserFile("Android/media/com.whatsapp", "msgstore.db"))
        assertFalse(isUserFile("Documents/.git", "index"))
        assertFalse(isUserFile("Documents", ".nomedia"))
    }
}
