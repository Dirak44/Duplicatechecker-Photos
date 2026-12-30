package io.github.dirak44.duplicatechecker.data

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.github.dirak44.duplicatechecker.R
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.text.DateFormat
import java.util.Date
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Das NAS weist sich mit einem Zertifikat aus, dem Android nicht vertraut. Der Nutzer muss es bestätigen. */
class UntrustedCertificate(val fingerprint: String, val subject: String, val validUntil: String) :
    IOException("untrusted certificate")

class SessionExpired : UserError(R.string.session_expired)

class SynologyError(val code: Int, text: Int = R.string.nas_error) : UserError(text, code)

/**
 * Zugriff auf Synology Photos und File Station über dieselbe Schnittstelle wie deren Weboberflächen.
 * Die von Synology Photos ist nicht offiziell dokumentiert. Darum wird jede Löschung danach nachgeprüft.
 *
 * @param base Adresse aus [parseNasAddress]
 * @param trusted SHA-256 des vom Nutzer bestätigten Zertifikats
 * @param onWaiting meldet, ob die App gerade auf eine unterbrochene Verbindung wartet
 */
class Synology(
    val base: String,
    private val trusted: String?,
    private val onWaiting: (Boolean) -> Unit = {},
) {
    /** Während eines Scans kurze Verbindungsabbrüche überstehen, statt sofort aufzugeben. */
    @Volatile
    var patient = false

    private var sid: String? = null
    private var token: String? = null
    private val trust = PinnedTrust(trusted)
    private val sockets = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory

    // Immer derselbe Prüfer, sonst baut Android für jede Anfrage eine neue Verbindung auf.
    private val hostnames = HttpsURLConnection.getDefaultHostnameVerifier().let { default ->
        HostnameVerifier { host, session ->
            default.verify(host, session) ||
                (session.peerCertificates.first() as X509Certificate).fingerprint() == trusted
        }
    }
    private val folders = ConcurrentHashMap<String, String>()
    private val checksumFailures = AtomicInteger()

    suspend fun login(user: String, password: String, otp: String) = withContext(Dispatchers.IO) {
        val params = buildMap {
            put("account", user)
            put("passwd", password)
            put("format", "sid")
            put("enable_syno_token", "yes")
            if (otp.isNotBlank()) put("otp_code", otp.trim())
        }
        val data = try {
            call("SYNO.API.Auth", 7, "login", params)
        } catch (e: SynologyError) {
            throw SynologyError(e.code, loginReason(e.code))
        }
        sid = data.getString("sid")
        token = data.optString("synotoken").ifEmpty { null }
    }

    suspend fun logout() = withContext(Dispatchers.IO) {
        try {
            if (sid != null) call("SYNO.API.Auth", 7, "logout", emptyMap())
        } catch (_: IOException) {
            // Die Sitzung läuft auf dem NAS sonst von selbst ab.
        }
        sid = null
        token = null
    }

    /** Alle Dateien im eigenen und, falls zugänglich, im geteilten Bereich. */
    suspend fun list(onCount: (Int) -> Unit = {}): List<MediaItem> = withContext(Dispatchers.IO) {
        val own = listSpace(Space.PERSONAL, onCount)
        val team = try {
            listSpace(Space.TEAM) { onCount(own.size + it) }
        } catch (_: SynologyError) {
            // Der geteilte Bereich ist oft ausgeschaltet oder für diesen Benutzer gesperrt.
            emptyList()
        }
        own + team
    }

    private suspend fun listSpace(space: Space, onCount: (Int) -> Unit): List<MediaItem> {
        val items = LinkedHashMap<String, MediaItem>()
        var offset = 0
        while (true) {
            val data = retrying {
                call(
                    "${space.api}.Browse.Item", 1, "list",
                    mapOf("offset" to "$offset", "limit" to "$PAGE", "additional" to "[\"thumbnail\"]"),
                )
            }
            val page = data.getJSONArray("list")
            for (i in 0 until page.length()) {
                parseItem(page.getJSONObject(i), space).let { items[it.key] = it }
            }
            onCount(items.size)
            if (page.length() < PAGE) return items.values.toList()
            offset += PAGE
        }
    }

    /** SHA-256 über den heruntergeladenen Inhalt. */
    suspend fun sha256(item: MediaItem): String? = download(item, "SHA-256")

    /**
     * MD5 des ganzen Inhalts. Grosse Dateien rechnet das NAS selbst, das spart den Download.
     * Geht das nicht, etwa ohne Recht auf File Station, lädt die App die Datei herunter.
     */
    suspend fun md5(item: MediaItem): String? {
        if (item.size >= SMALL_FILE && checksumFailures.get() < MAX_CHECKSUM_FAILURES) {
            val onNas = try {
                // Nur wenn dort eine Datei gleicher Grösse liegt, ist es sicher die richtige.
                pathOf(item)?.takeIf { fileInfo(it)?.size == item.size }?.let { remoteMd5(it) }
            } catch (_: UserError) {
                null
            }
            if (onNas != null) {
                checksumFailures.set(0)
                return onNas
            }
            checksumFailures.incrementAndGet()
        }
        return download(item, "MD5")?.asMd5()
    }

    private suspend fun download(item: MediaItem, algorithm: String): String? = withContext(Dispatchers.IO) {
        try {
            retrying {
                open(
                    "${item.space.api}.Download", 1, "download",
                    mapOf("unit_id" to "[${item.thumbId}]", "force_download" to "true"),
                ).use { it.checksum(item.size, algorithm) }
            }
        } catch (_: SynologyError) {
            null
        }
    }

    /** Der Pfad in File Station: Synology Photos kennt nur den Pfad innerhalb seines Bereichs. */
    private suspend fun pathOf(item: MediaItem): String? {
        if (item.folderId == 0L) return null
        val folder = folders["${item.area}${item.folderId}"] ?: withContext(Dispatchers.IO) {
            retrying { call("${item.space.api}.Browse.Folder", 1, "get", mapOf("id" to "${item.folderId}")) }
                .optJSONObject("folder")?.optString("name").orEmpty()
        }.also { folders["${item.area}${item.folderId}"] = it }
        if (!folder.startsWith("/")) return null
        return "${item.space.root}${folder.trimEnd('/')}/${item.name}"
    }

    /** Freigegebene Ordner, die dieser Benutzer in File Station sieht. */
    suspend fun shares(): List<String> = withContext(Dispatchers.IO) {
        val shares = call("SYNO.FileStation.List", 2, "list_share", emptyMap()).getJSONArray("shares").objects()
            .map { it.getString("path") }
        // «homes» enthält auch das eigene «home». Dieselbe Datei sähe sonst wie ein Duplikat aus.
        if ("/home" in shares) shares - "/homes" else shares
    }

    /** Alle Dateien in [roots] samt Unterordnern und die Zahl der Ordner, die sich nicht öffnen liessen. */
    suspend fun listFiles(roots: Collection<String>, onCount: (Int) -> Unit): Pair<List<MediaItem>, Int> =
        withContext(Dispatchers.IO) {
            val files = LinkedHashMap<String, MediaItem>()
            var skipped = 0
            val limit = Semaphore(PARALLEL_FOLDERS)
            var level = roots.toList()
            while (level.isNotEmpty()) {
                val pages = coroutineScope {
                    level.map { folder -> async { limit.withPermit { listFolder(folder) } } }.awaitAll()
                }
                skipped += pages.count { it == null }
                val entries = pages.filterNotNull().flatten()
                // Ein Pfad auf der Festplatte zählt nur einmal, auch wenn er über zwei Ordner erreichbar ist.
                entries.mapNotNull { it.item }.forEach { files.putIfAbsent(it.thumbKey, it) }
                onCount(files.size)
                level = entries.mapNotNull { it.subfolder }
            }
            files.values.toList() to skipped
        }

    private suspend fun listFolder(folder: String): List<Entry>? {
        val entries = mutableListOf<Entry>()
        while (true) {
            val page = try {
                retrying {
                    call(
                        "SYNO.FileStation.List", 2, "list",
                        mapOf(
                            "folder_path" to quote(folder),
                            "offset" to "${entries.size}", "limit" to "$PAGE", "additional" to FILE_DETAILS,
                        ),
                    )
                }.getJSONArray("files").objects()
            } catch (_: SynologyError) {
                return null
            }
            page.mapTo(entries, ::parseFile)
            if (page.size < PAGE) return entries
        }
    }

    suspend fun fileHash(item: MediaItem): String? = try {
        remoteMd5(item.key)
    } catch (_: SynologyError) {
        null
    }

    /** Der jetzige Stand dieser Dateien. Was es nicht mehr gibt, fehlt. */
    suspend fun filesNow(items: List<MediaItem>): List<MediaItem> = coroutineScope {
        val limit = Semaphore(PARALLEL_FOLDERS)
        items.map { async { limit.withPermit { fileInfo(it.key) } } }.awaitAll().filterNotNull()
    }

    /** null heisst: Diese Datei gibt es sicher nicht. Andere Fehler werden geworfen. */
    private suspend fun fileInfo(path: String): MediaItem? = withContext(Dispatchers.IO) {
        try {
            val files = retrying {
                call(
                    "SYNO.FileStation.List", 2, "getinfo",
                    mapOf("path" to quoteAll(listOf(path)), "additional" to FILE_DETAILS),
                )
            }.getJSONArray("files").objects()
            val file = files.firstOrNull() ?: throw SynologyError(0)
            val code = file.optInt("code")
            if (code != 0 || file.optJSONObject("additional")?.has("size") != true) throw SynologyError(code)
            parseFile(file).item
        } catch (e: SynologyError) {
            if (e.code == NO_SUCH_FILE) null else throw e
        }
    }

    private suspend fun remoteMd5(path: String): String? =
        retrying { runTask("SYNO.FileStation.MD5", mapOf("file_path" to quote(path))) }
            .optString("md5").takeIf { it.length == 32 }?.lowercase()?.asMd5()

    /** Startet eine Aufgabe auf dem NAS und wartet, bis sie fertig ist. */
    private suspend fun runTask(api: String, params: Map<String, String>): JSONObject = withContext(Dispatchers.IO) {
        val task = mapOf("taskid" to quote(call(api, 2, "start", params).getString("taskid")))
        var finished = false
        try {
            var pause = 50L
            var status = call(api, 2, "status", task)
            while (!status.optBoolean("finished")) {
                delay(pause)
                pause = (pause * 2).coerceAtMost(1000)
                status = call(api, 2, "status", task)
            }
            finished = true
            status
        } finally {
            // Nach dem Abbrechen soll das NAS nicht weiterrechnen.
            if (!finished) {
                withContext(NonCancellable) {
                    try {
                        call(api, 2, "stop", task)
                    } catch (_: IOException) {
                        // Dann läuft diese eine Aufgabe auf dem NAS noch zu Ende.
                    }
                }
            }
        }
    }

    /** Löscht in File Station und liefert nur, was danach wirklich weg ist. */
    suspend fun deleteFiles(items: List<MediaItem>): Set<String> {
        var failure: SynologyError? = null
        for (chunk in items.chunked(DELETE_BATCH)) {
            try {
                val paths = quoteAll(chunk.map { it.key })
                runTask("SYNO.FileStation.Delete", mapOf("path" to paths, "recursive" to "false"))
            } catch (e: SynologyError) {
                failure = e
            }
        }
        val left = filesNow(items).mapTo(mutableSetOf()) { it.key }
        val gone = items.map { it.key }.filterTo(mutableSetOf()) { it !in left }
        if (gone.isEmpty() && failure != null) throw failure
        return gone
    }

    private suspend fun <T> retrying(block: suspend () -> T): T {
        var attempt = 0
        while (true) {
            try {
                val value = block()
                if (attempt > 0) onWaiting(false)
                return value
            } catch (e: IOException) {
                if (!patient || e is UserError || e is UntrustedCertificate || attempt == RETRY_SECONDS.size) throw e
                onWaiting(true)
                delay(RETRY_SECONDS[attempt++] * 1000L)
            }
        }
    }

    suspend fun thumbnail(item: MediaItem): Bitmap? = withContext(Dispatchers.IO) {
        if (item.thumbKey.isEmpty()) return@withContext null
        try {
            open(
                "${item.space.api}.Thumbnail", 1, "get",
                mapOf(
                    "id" to "${item.thumbId}",
                    "cache_key" to quote(item.thumbKey),
                    "type" to "\"unit\"",
                    "size" to "\"sm\"",
                ),
            ).use { BitmapFactory.decodeStream(it) }
        } catch (_: IOException) {
            null
        }
    }

    /** Löscht und liefert nur die Schlüssel, die danach wirklich nicht mehr vorhanden sind. */
    suspend fun delete(items: List<MediaItem>): Set<String> = withContext(Dispatchers.IO) {
        var failure: IOException? = null
        try {
            for ((space, own) in items.groupBy { it.space }) {
                for (chunk in own.chunked(DELETE_BATCH)) {
                    val ids = JSONArray(chunk.map { it.id }).toString()
                    call("${space.api}.Browse.Item", 1, "delete", mapOf("id" to ids))
                }
            }
        } catch (e: SynologyError) {
            failure = e
        }
        // Direkt je Bereich abfragen: list() würde einen gesperrten Bereich still als leer melden.
        val left = items.map { it.space }.distinct().flatMap { listSpace(it) {} }.mapTo(mutableSetOf()) { it.key }
        val gone = items.map { it.key }.filterTo(mutableSetOf()) { it !in left }
        if (gone.isEmpty() && failure != null) throw failure
        gone
    }

    private fun call(api: String, version: Int, method: String, params: Map<String, String>): JSONObject {
        val text = request(api, version, method, params).use { it.readBytes().decodeToString() }
        return parseResponse(text)
    }

    /** Öffnet eine Binärantwort. Fehler meldet DSM auch hier als JSON. */
    private fun open(api: String, version: Int, method: String, params: Map<String, String>): InputStream {
        val stream = request(api, version, method, params)
        if (stream.isJson) {
            stream.use { parseResponse(it.readBytes().decodeToString()) }
            throw SynologyError(0)
        }
        return stream
    }

    private class Response(private val inner: InputStream, val isJson: Boolean, private val close: () -> Unit) :
        InputStream() {
        private var complete = false

        override fun read() = inner.read().also { complete = it < 0 }
        override fun read(b: ByteArray, off: Int, len: Int) =
            inner.read(b, off, len).also { complete = it < 0 }

        /** Ganz gelesen bleibt die Verbindung für die nächste Anfrage offen. */
        override fun close() = if (complete) inner.close() else close.invoke()
    }

    private fun request(api: String, version: Int, method: String, params: Map<String, String>): Response {
        // Alles im Body statt in der URL, damit Passwort und Sitzung nicht in Protokollen landen.
        val all = mapOf("api" to api, "version" to "$version", "method" to method) + params +
            listOfNotNull(sid?.let { "_sid" to it })
        val body = all.entries
            .joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
            .toByteArray()
        val connection = URL("$base/webapi/entry.cgi").openConnection() as HttpsURLConnection
        connection.apply {
            sslSocketFactory = sockets
            hostnameVerifier = hostnames
            instanceFollowRedirects = false
            connectTimeout = 10_000
            readTimeout = 60_000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            token?.let { setRequestProperty("X-SYNO-TOKEN", it) }
        }
        try {
            connection.outputStream.use { it.write(body) }
            if (connection.responseCode != 200) {
                throw IOException("HTTP ${connection.responseCode}")
            }
            val type = connection.contentType.orEmpty()
            val isJson = "json" in type || type.startsWith("text/plain")
            return Response(connection.inputStream, isJson) { connection.disconnect() }
        } catch (e: SSLException) {
            connection.disconnect()
            // Auch ein Zertifikat für einen anderen Namen landet hier, etwa bei Zugriff per IP-Adresse.
            val seen = trust.lastSeen
            if (seen != null && seen.fingerprint() != trusted &&
                (e is SSLPeerUnverifiedException || e.causes().any { it is CertificateException })
            ) {
                throw seen.toUntrusted()
            }
            throw e
        } catch (e: IOException) {
            connection.disconnect()
            throw e
        }
    }

    internal enum class Space(val api: String, val area: Area, val prefix: String, val root: String) {
        PERSONAL("SYNO.Foto", Area.NAS_PERSONAL, "p", "/home/Photos"),
        TEAM("SYNO.FotoTeam", Area.NAS_TEAM, "t", "/photo"),
    }

    private val MediaItem.space: Space get() = Space.entries.first { it.area == area }

    internal class Entry(val item: MediaItem?, val subfolder: String?)

    internal companion object {
        private const val PAGE = 1000
        private const val DELETE_BATCH = 100
        private const val PARALLEL_FOLDERS = 4
        private const val NO_PERMISSION = 105
        private const val NO_SUCH_FILE = 408
        private const val FILE_DETAILS = "[\"size\",\"time\",\"real_path\"]"

        /** Kleinere Dateien sind schneller heruntergeladen, als das NAS eine Aufgabe startet. */
        private const val SMALL_FILE = 1_000_000L
        private const val MAX_CHECKSUM_FAILURES = 5
        private val RETRY_SECONDS = listOf(3, 10, 30, 60, 120)

        /** Gleich lang wie SHA-256 für den Speicher, aber nie damit verwechselbar. */
        private fun String.asMd5() = padEnd(64, '-')

        /** Papierkorb, Vorschaubilder, Schnappschüsse und versteckte Einträge bleiben aussen vor. */
        fun parseFile(json: JSONObject): Entry {
            val path = json.getString("path")
            val name = json.getString("name")
            if (name.first() in "#@.") return Entry(null, null)
            if (json.optBoolean("isdir")) return Entry(null, path)
            val details = json.getJSONObject("additional")
            val time = details.optJSONObject("time")?.optLong("mtime", 0) ?: 0
            return Entry(
                MediaItem(
                    key = path,
                    name = name,
                    size = details.getLong("size"),
                    time = time * 1000,
                    dateText = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(time * 1000)),
                    area = Area.NAS_FILES,
                    kind = Kind.FILE,
                    id = 0,
                    thumbKey = details.optString("real_path").ifEmpty { path },
                    folder = path.substringBeforeLast('/'),
                ),
                null,
            )
        }

        /** JSONObject.quote macht aus «/» ein «\/». Pfade gehen besser unverändert ans NAS. */
        private fun quote(text: String) = JSONObject.quote(text).replace("\\/", "/")

        private fun quoteAll(texts: List<String>) = texts.joinToString(",", "[", "]", transform = ::quote)

        private fun JSONArray.objects() = List(length(), ::getJSONObject)

        fun parseResponse(text: String): JSONObject {
            val json = try {
                JSONObject(text)
            } catch (_: JSONException) {
                throw UserError(R.string.not_a_nas)
            }
            if (json.optBoolean("success")) return json.optJSONObject("data") ?: JSONObject()
            val code = json.optJSONObject("error")?.optInt("code") ?: 0
            if (code in setOf(106, 107, 119)) throw SessionExpired()
            if (code == NO_PERMISSION) throw SynologyError(code, R.string.nas_forbidden)
            throw SynologyError(code)
        }

        fun parseItem(json: JSONObject, space: Space): MediaItem {
            val id = json.getLong("id")
            val thumb = json.optJSONObject("additional")?.optJSONObject("thumbnail")
            val time = json.optLong("time") * 1000
            // Synology speichert die Ortszeit der Aufnahme, als wäre sie UTC.
            val format = DateFormat.getDateInstance(DateFormat.MEDIUM).apply { timeZone = TimeZone.getTimeZone("UTC") }
            return MediaItem(
                key = "${space.prefix}$id",
                name = json.optString("filename"),
                size = json.optLong("filesize"),
                time = time,
                dateText = format.format(Date(time)),
                area = space.area,
                kind = if (json.optString("type") == "video") Kind.VIDEO else Kind.PHOTO,
                id = id,
                thumbId = thumb?.optLong("unit_id")?.takeIf { it > 0 } ?: id,
                thumbKey = thumb?.optString("cache_key").orEmpty(),
                folderId = json.optLong("folder_id"),
            )
        }

        private fun loginReason(code: Int): Int = when (code) {
            400 -> R.string.login_400
            401 -> R.string.login_401
            402 -> R.string.login_402
            403 -> R.string.login_403
            404 -> R.string.login_404
            406 -> R.string.login_406
            407 -> R.string.login_407
            408, 409, 410 -> R.string.login_408
            else -> R.string.login_other
        }
    }
}

private fun Throwable.causes() = generateSequence(this) { it.cause }

private fun X509Certificate.fingerprint(): String =
    MessageDigest.getInstance("SHA-256").digest(encoded).toHex()

private fun X509Certificate.toUntrusted() = UntrustedCertificate(
    fingerprint = fingerprint(),
    subject = subjectX500Principal.name,
    validUntil = DateFormat.getDateInstance(DateFormat.MEDIUM).format(notAfter),
)

/** Normale Prüfung durch Android, zusätzlich genau ein vom Nutzer bestätigtes Zertifikat. */
@SuppressLint("CustomX509TrustManager")
private class PinnedTrust(private val trusted: String?) : X509TrustManager {
    @Volatile
    var lastSeen: X509Certificate? = null
        private set

    private val system = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        .apply { init(null as KeyStore?) }
        .trustManagers.filterIsInstance<X509TrustManager>().first()

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        lastSeen = chain[0]
        if (trusted != null && chain[0].fingerprint() == trusted) return
        system.checkServerTrusted(chain, authType)
    }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
        system.checkClientTrusted(chain, authType)

    override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
}
