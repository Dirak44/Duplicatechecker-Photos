package io.github.dirak44.duplicatechecker.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdaterTest {
    private val good = "https://github.com/Dirak44/Duplicatechecker-Photos/releases/download/build-7/app.apk"

    private fun release(tag: String = "build-7", url: String = good, digest: String = "sha256:ab") =
        """{"tag_name":"$tag","assets":[{"name":"app.apk","size":9,"digest":"$digest","browser_download_url":"$url"}]}"""

    @Test
    fun `Release wird gelesen`() {
        assertEquals(Update(7, good, 9, "ab"), Updater.parseRelease(release()))
    }

    @Test
    fun `fremde und unvollstaendige Eintraege werden abgelehnt`() {
        assertNull(Updater.parseRelease(release(url = "https://example.com/app.apk")))
        assertNull(Updater.parseRelease(release(digest = "")))
        assertNull(Updater.parseRelease(release(tag = "v1")))
        assertNull(Updater.parseRelease("""{"tag_name":"build-7","assets":[]}"""))
        assertNull(Updater.parseRelease("kein JSON"))
    }
}
