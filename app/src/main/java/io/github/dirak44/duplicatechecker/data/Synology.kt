package io.github.dirak44.duplicatechecker.data

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Das NAS weist sich mit einem Zertifikat aus, dem Android nicht vertraut. Der Nutzer muss es bestätigen. */
class UntrustedCertificate(val fingerprint: String, val subject: String, val validUntil: String) :
    IOException("Zertifikat nicht vertrauenswürdig")

class SessionExpired : IOException("Die Anmeldung ist abgelaufen. Bitte melde dich neu an.")

class SynologyError(val code: Int, message: String) : IOException(message)

/**
 * Zugriff auf Synology Photos über dieselbe Schnittstelle wie dessen Weboberfläche.
 * Synology dokumentiert sie nicht offiziell. Darum wird jede Löschung danach nachgeprüft.
 *
 * @param base Adresse aus [parseNasAddress]
 * @param trusted SHA-256 des vom Nutzer bestätigten Zertifikats
 */
class Synology(private val base: String, private val trusted: String?) {
    private var sid: String? = null
    private var token: String? = null
    private val trust = PinnedTrust(trusted)
    private val sockets = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory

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
            throw SynologyError(e.code, loginMessage(e.code))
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

    private fun listSpace(space: Space, onCount: (Int) -> Unit): List<MediaItem> {
        val items = LinkedHashMap<String, MediaItem>()
        var offset = 0
        while (true) {
            val data = call(
                "${space.api}.Browse.Item", 1, "list",
                mapOf("offset" to "$offset", "limit" to "$PAGE", "additional" to "[\"thumbnail\"]"),
            )
            val page = data.getJSONArray("list")
            for (i in 0 until page.length()) {
                parseItem(page.getJSONObject(i), space).let { items[it.key] = it }
            }
            onCount(items.size)
            if (page.length() < PAGE) return items.values.toList()
            offset += PAGE
        }
    }

    suspend fun hash(item: MediaItem): String? = withContext(Dispatchers.IO) {
        try {
            open(
                "${item.space.api}.Download", 1, "download",
                mapOf("unit_id" to "[${item.thumbId}]", "force_download" to "true"),
            ).use { it.sha256(item.size) }
        } catch (_: SynologyError) {
            null
        }
    }

    suspend fun thumbnail(item: MediaItem): Bitmap? = withContext(Dispatchers.IO) {
        if (item.thumbKey.isEmpty()) return@withContext null
        try {
            open(
                "${item.space.api}.Thumbnail", 1, "get",
                mapOf(
                    "id" to "${item.thumbId}",
                    "cache_key" to JSONObject.quote(item.thumbKey),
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
            throw SynologyError(0, "Das NAS hat statt der Datei eine andere Antwort geschickt.")
        }
        return stream
    }

    private class Response(private val inner: InputStream, val isJson: Boolean, private val close: () -> Unit) :
        InputStream() {
        override fun read() = inner.read()
        override fun read(b: ByteArray, off: Int, len: Int) = inner.read(b, off, len)
        override fun close() {
            close.invoke()
        }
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
            val default = HttpsURLConnection.getDefaultHostnameVerifier()
            setHostnameVerifier { host, session ->
                default.verify(host, session) ||
                    (session.peerCertificates.first() as X509Certificate).fingerprint() == trusted
            }
            instanceFollowRedirects = false
            connectTimeout = 10_000
            readTimeout = 60_000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            token?.let { setRequestProperty("X-SYNO-TOKEN", it) }
            setFixedLengthStreamingMode(body.size)
        }
        try {
            connection.outputStream.use { it.write(body) }
            if (connection.responseCode != 200) {
                throw IOException("Das NAS antwortet mit Fehler ${connection.responseCode}.")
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

    internal enum class Space(val api: String, val label: String, val prefix: String) {
        PERSONAL("SYNO.Foto", "Mein Bereich", "p"),
        TEAM("SYNO.FotoTeam", "Geteilter Bereich", "t"),
    }

    private val MediaItem.space: Space get() = Space.entries.first { it.label == area }

    internal companion object {
        private const val PAGE = 1000
        private const val DELETE_BATCH = 100

        fun parseResponse(text: String): JSONObject {
            val json = try {
                JSONObject(text)
            } catch (_: JSONException) {
                throw IOException("Unter dieser Adresse antwortet kein Synology-NAS.")
            }
            if (json.optBoolean("success")) return json.optJSONObject("data") ?: JSONObject()
            val code = json.optJSONObject("error")?.optInt("code") ?: 0
            if (code in setOf(106, 107, 119)) throw SessionExpired()
            throw SynologyError(code, "Das NAS meldet Fehler $code.")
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
                area = space.label,
                isVideo = json.optString("type") == "video",
                id = id,
                thumbId = thumb?.optLong("unit_id")?.takeIf { it > 0 } ?: id,
                thumbKey = thumb?.optString("cache_key").orEmpty(),
            )
        }

        fun loginMessage(code: Int): String = loginReason(code) + " (Fehler $code)"

        private fun loginReason(code: Int): String = when (code) {
            400 -> "Benutzer oder Passwort ist falsch."
            401 -> "Dieses Konto ist deaktiviert."
            402 -> "Dieses Konto darf sich hier nicht anmelden."
            403 -> "Benutzer und Passwort stimmen. Es fehlt noch der 2FA-Code."
            404 -> "Der 2FA-Code ist falsch oder abgelaufen."
            406 -> "Das NAS verlangt 2FA. Richte sie zuerst in DSM ein."
            407 -> "Das NAS hat diese IP-Adresse nach zu vielen Versuchen gesperrt."
            408, 409, 410 -> "Das Passwort ist abgelaufen. Ändere es zuerst in DSM."
            else -> "Anmeldung fehlgeschlagen."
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
