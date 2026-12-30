package io.github.dirak44.duplicatechecker.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import io.github.dirak44.duplicatechecker.R
import io.github.dirak44.duplicatechecker.UpdateReceiver
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/** Eine Version unter «Releases» auf GitHub. */
data class Update(val build: Int, val url: String, val size: Long, val sha256: String)

/** Holt neue Versionen von GitHub. Android installiert sie nur, wenn sie gleich unterschrieben sind wie diese App. */
class Updater(private val context: Context) {
    private val installed = context.packageManager.getPackageInfo(context.packageName, 0)
    val build = installed.longVersionCode
    val versionName = installed.versionName.orEmpty()

    /** Die neuste Version, oder null, wenn diese hier aktuell ist. */
    suspend fun check(): Update? = withContext(Dispatchers.IO) {
        val connection = open(LATEST)
        try {
            parseRelease(connection.inputStream.use { it.readBytes().decodeToString() })?.takeIf { it.build > build }
        } finally {
            connection.disconnect()
        }
    }

    /** Lädt direkt in den Installer von Android. Danach fragt Android den Nutzer, siehe [UpdateReceiver]. */
    suspend fun install(update: Update, onProgress: (Long) -> Unit) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        installer.mySessions.forEach { installer.abandonSession(it.sessionId) }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(update.size)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("app.apk", 0, update.size).use { out ->
                    val digest = MessageDigest.getInstance("SHA-256")
                    val connection = open(update.url)
                    try {
                        connection.inputStream.use { input ->
                            val buffer = ByteArray(64 * 1024)
                            var done = 0L
                            while (true) {
                                ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                digest.update(buffer, 0, read)
                                out.write(buffer, 0, read)
                                done += read
                                onProgress(done)
                            }
                        }
                    } finally {
                        connection.disconnect()
                    }
                    if (digest.digest().toHex() != update.sha256) throw UserError(R.string.update_damaged)
                    session.fsync(out)
                }
                val answer = Intent(context, UpdateReceiver::class.java)
                // Android trägt das Ergebnis in den Intent ein, darum muss er veränderbar sein.
                val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                session.commit(
                    PendingIntent.getBroadcast(context, 0, answer, PendingIntent.FLAG_UPDATE_CURRENT or mutable)
                        .intentSender,
                )
            }
        } catch (e: Throwable) {
            try {
                installer.abandonSession(id)
            } catch (_: SecurityException) {
                // Die Sitzung gibt es schon nicht mehr.
            }
            throw e
        }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000
        readTimeout = 30_000
        setRequestProperty("User-Agent", "Duplicatechecker")
        if (responseCodeOrDisconnect() != 200) throw IOException("HTTP $responseCode")
    }

    private fun HttpURLConnection.responseCodeOrDisconnect(): Int = try {
        responseCode
    } catch (e: IOException) {
        disconnect()
        throw e
    }

    internal companion object {
        private const val REPO = "Dirak44/Duplicatechecker-Photos"
        private const val LATEST = "https://api.github.com/repos/$REPO/releases/latest"

        /** null, wenn der Eintrag keine vollständige APK dieses Projekts enthält. */
        fun parseRelease(text: String): Update? = try {
            val json = JSONObject(text)
            val build = json.getString("tag_name").removePrefix("build-").toIntOrNull()
            val assets = json.getJSONArray("assets")
            (0 until assets.length()).map(assets::getJSONObject)
                .firstOrNull { it.getString("name").endsWith(".apk") }
                ?.let { apk ->
                    val url = apk.getString("browser_download_url")
                    val digest = apk.optString("digest")
                    if (build != null && url.startsWith("https://github.com/$REPO/releases/download/") &&
                        digest.startsWith("sha256:")
                    ) {
                        Update(build, url, apk.getLong("size"), digest.removePrefix("sha256:"))
                    } else {
                        null
                    }
                }
        } catch (_: JSONException) {
            null
        }
    }
}
