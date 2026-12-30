package io.github.dirak44.duplicatechecker.data

import java.io.File
import java.security.MessageDigest

/**
 * Merkt sich berechnete Prüfsummen, damit ein abgebrochener Scan nicht von vorne beginnt.
 * Eine geänderte Datei braucht einen anderen Schlüssel. Gespeichert wird auch vom Schlüssel nur die Prüfsumme.
 */
class HashCache(private val file: File) {
    private val known: MutableMap<String, String> by lazy {
        val map = HashMap<String, String>()
        if (file.exists()) {
            file.forEachLine { line ->
                // Eine beim Absturz halb geschriebene Zeile passt nicht zur Länge und wird übergangen.
                if (line.length == 2 * HASH_LENGTH + 1) map[line.take(HASH_LENGTH)] = line.takeLast(HASH_LENGTH)
            }
        }
        map
    }

    @Synchronized
    fun get(key: String): String? = known[digest(key)]

    @Synchronized
    fun put(key: String, hash: String) {
        val id = digest(key)
        if (known.put(id, hash) != hash) file.appendText("\n$id $hash")
    }

    private fun digest(key: String) = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).toHex()

    private companion object {
        const val HASH_LENGTH = 64
    }
}
