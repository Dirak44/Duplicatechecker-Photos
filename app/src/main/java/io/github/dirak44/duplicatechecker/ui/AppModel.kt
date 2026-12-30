package io.github.dirak44.duplicatechecker.ui

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageInstaller
import android.graphics.Bitmap
import android.provider.MediaStore
import android.util.LruCache
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.core.content.edit
import io.github.dirak44.duplicatechecker.R
import io.github.dirak44.duplicatechecker.ScanService
import io.github.dirak44.duplicatechecker.data.Area
import io.github.dirak44.duplicatechecker.data.DuplicateGroup
import io.github.dirak44.duplicatechecker.data.HashCache
import io.github.dirak44.duplicatechecker.data.MediaItem
import io.github.dirak44.duplicatechecker.data.PhoneFiles
import io.github.dirak44.duplicatechecker.data.PhoneGallery
import io.github.dirak44.duplicatechecker.data.ScanResult
import io.github.dirak44.duplicatechecker.data.SessionExpired
import io.github.dirak44.duplicatechecker.data.Synology
import io.github.dirak44.duplicatechecker.data.UntrustedCertificate
import io.github.dirak44.duplicatechecker.data.Update
import io.github.dirak44.duplicatechecker.data.Updater
import io.github.dirak44.duplicatechecker.data.UserError
import io.github.dirak44.duplicatechecker.data.defaultSelection
import io.github.dirak44.duplicatechecker.data.findDuplicates
import io.github.dirak44.duplicatechecker.data.parseNasAddress
import io.github.dirak44.duplicatechecker.data.safeToDelete
import io.github.dirak44.duplicatechecker.data.toggle
import io.github.dirak44.duplicatechecker.data.without
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException

/** @property files Dateien aller Art statt Fotos und Videos. */
enum class Source(val onNas: Boolean, val files: Boolean) {
    PHONE(onNas = false, files = false),
    PHONE_FILES(onNas = false, files = true),
    NAS(onNas = true, files = false),
    NAS_FILES(onNas = true, files = true),
}

enum class Screen { HOME, LOGIN, FOLDERS, SCAN, RESULTS }

data class UiState(
    val screen: Screen = Screen.HOME,
    val source: Source = Source.PHONE,
    val busy: Boolean = false,
    val message: String? = null,
    // NAS-Anmeldung
    val address: String = "",
    val user: String = "",
    val signedIn: Boolean = false,
    /** Bleibt stehen, bis der nächste Versuch startet. */
    val loginError: String? = null,
    val certificate: UntrustedCertificate? = null,
    /** Freigegebene Ordner auf dem NAS, null solange sie laden. */
    val folders: List<String>? = null,
    val chosenFolders: Set<String> = emptySet(),
    // Update
    val version: String = "",
    val update: Update? = null,
    /** Bereits geladene Bytes, null wenn gerade nichts lädt. */
    val updateBytes: Long? = null,
    // Scan
    val found: Int = 0,
    val doneBytes: Long = 0,
    val totalBytes: Long = 0,
    /** Verbindung zum NAS unterbrochen, die App versucht es erneut. */
    val waiting: Boolean = false,
    // Ergebnis
    val result: ScanResult? = null,
    val selected: Set<String> = emptySet(),
    /** Wartende Rückfrage von Android vor dem Löschen auf dem Handy. */
    val trashRequest: PendingIntent? = null,
) {
    val selectedItems: List<MediaItem>
        get() = result?.groups.orEmpty().flatMap(DuplicateGroup::items).filter { it.key in selected }
}

class AppModel(private val app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val hashes = HashCache(File(app.filesDir, "hashes.txt"))

    /** Ob die App gerade auf dem Bildschirm ist. Sonst meldet eine Benachrichtigung das Ende des Scans. */
    var visible = false

    private val prefs = app.getSharedPreferences("nas", Context.MODE_PRIVATE)
    private val phone = PhoneGallery(app)
    private val phoneFiles = PhoneFiles(app)
    private val updater = Updater(app)
    private var updating: Job? = null
    private var nas: Synology? = null
    private var scan: Job? = null
    private var pendingTrash: Set<String> = emptySet()
    private val thumbnails = LruCache<String, Bitmap>(200)

    private val _state = MutableStateFlow(
        UiState(
            address = prefs.getString("address", "").orEmpty(),
            user = prefs.getString("user", "").orEmpty(),
            chosenFolders = prefs.getStringSet("folders", null).orEmpty().toSet(),
            version = "${updater.versionName} (${updater.build})",
        ),
    )
    val state = _state.asStateFlow()

    init {
        checkForUpdate(asked = false)
    }

    fun messageShown() = _state.update { it.copy(message = null) }

    fun show(@StringRes message: Int) = show(text(message))

    private fun show(message: String) = _state.update { it.copy(message = message) }

    fun openNas(source: Source) = when {
        !_state.value.signedIn -> _state.update { it.copy(screen = Screen.LOGIN, source = source) }
        source == Source.NAS_FILES -> openFolders()
        else -> startScan(source)
    }

    private fun openFolders() {
        scan?.cancel()
        _state.update { it.copy(screen = Screen.FOLDERS, source = Source.NAS_FILES, folders = null) }
        scan = scope.launch {
            guarded {
                val folders = nasOrThrow().shares()
                _state.update { it.copy(folders = folders, chosenFolders = it.chosenFolders intersect folders.toSet()) }
            }
        }
    }

    fun toggleFolder(path: String) = _state.update {
        it.copy(chosenFolders = if (path in it.chosenFolders) it.chosenFolders - path else it.chosenFolders + path)
    }

    fun scanFolders() {
        prefs.edit { putStringSet("folders", _state.value.chosenFolders) }
        startScan(Source.NAS_FILES)
    }

    /** [asked]: Der Nutzer hat selbst gefragt und will auch hören, wenn es nichts Neues gibt. */
    fun checkForUpdate(asked: Boolean) {
        // Die Testversion ist eine eigene App, für sie gibt es keine Releases.
        if (app.packageName.endsWith(".debug")) {
            if (asked) show(R.string.update_debug)
            return
        }
        scope.launch {
            try {
                val update = updater.check()
                _state.update { it.copy(update = update) }
                if (update == null && asked) show(R.string.update_none)
            } catch (_: IOException) {
                if (asked) show(R.string.update_unreachable)
            }
        }
    }

    fun installUpdate() {
        val update = _state.value.update ?: return
        if (_state.value.updateBytes != null) return
        _state.update { it.copy(updateBytes = 0) }
        updating = scope.launch {
            try {
                updater.install(update) { bytes -> _state.update { it.copy(updateBytes = bytes) } }
            } catch (e: IOException) {
                _state.update {
                    it.copy(message = if (e is UserError) e.text() else text(R.string.update_unreachable))
                }
            } finally {
                _state.update { it.copy(updateBytes = null) }
            }
        }
    }

    fun updateEnded(status: Int) {
        when (status) {
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                show(R.string.update_signature)
            else -> show(R.string.update_failed)
        }
    }

    fun back() {
        // Während des Löschens nicht weg, sonst passt die Anzeige nicht mehr zum NAS.
        if (_state.value.busy && _state.value.screen == Screen.RESULTS) return
        scan?.cancel()
        _state.update {
            it.copy(screen = Screen.HOME, busy = false, loginError = null, result = null, selected = emptySet())
        }
    }

    fun cancelScan() {
        if (_state.value.screen == Screen.SCAN) back()
    }

    fun scanTimedOut() {
        if (_state.value.screen != Screen.SCAN) return
        back()
        report(text(R.string.scan_interrupted), text(R.string.scan_timeout))
    }

    private fun report(title: String, text: String) {
        if (visible) show(text) else ScanService.notifyDone(app, title, text)
    }

    fun login(address: String, user: String, password: String, otp: String) {
        val base = try {
            parseNasAddress(address)
        } catch (e: UserError) {
            return loginFailed(e.text())
        }
        if (user.isBlank() || password.isEmpty()) return loginFailed(text(R.string.login_incomplete))
        _state.update { it.copy(busy = true, loginError = null, address = address, user = user) }
        scan = scope.launch {
            try {
                val client = Synology(base, prefs.getString("cert:$base", null)) { waiting ->
                    _state.update { if (it.waiting == waiting) it else it.copy(waiting = waiting) }
                }
                client.login(user.trim(), password, otp)
                nas = client
                // Das Passwort wird bewusst nirgends gespeichert.
                prefs.edit { putString("address", address.trim()).putString("user", user.trim()) }
                _state.update { it.copy(busy = false, signedIn = true) }
                openNas(_state.value.source)
            } catch (e: UntrustedCertificate) {
                _state.update { it.copy(busy = false, certificate = e) }
            } catch (e: IOException) {
                loginFailed(e.text())
            }
        }
    }

    private fun loginFailed(reason: String?) = _state.update { it.copy(busy = false, loginError = reason) }

    fun answerCertificate(accept: Boolean) {
        val certificate = _state.value.certificate ?: return
        if (accept) {
            prefs.edit { putString("cert:${parseNasAddress(_state.value.address)}", certificate.fingerprint) }
        }
        _state.update { it.copy(certificate = null) }
    }

    fun logout() {
        val client = nas
        nas = null
        // Vorschaubilder vom NAS nicht über die Abmeldung hinaus behalten.
        thumbnails.evictAll()
        _state.update { it.copy(signedIn = false, message = text(R.string.signed_out)) }
        scope.launch { client?.logout() }
    }

    fun startScan(source: Source) {
        scan?.cancel()
        // Ein Update würde den Scan beenden.
        updating?.cancel()
        nas?.patient = true
        _state.update {
            it.copy(
                screen = Screen.SCAN, source = source, found = 0, doneBytes = 0, totalBytes = 0,
                waiting = false,
                result = null, selected = emptySet(), message = null,
            )
        }
        ScanService.start(app)
        scan = scope.launch {
            guarded {
                var skippedFolders = 0
                val onCount = { n: Int -> _state.update { it.copy(found = n) } }
                val items = if (source == Source.NAS_FILES) {
                    val (files, skipped) = nasOrThrow().listFiles(_state.value.chosenFolders, onCount)
                    skippedFolders = skipped
                    files
                } else {
                    list(source, onCount)
                }
                _state.update { it.copy(found = items.size) }
                val result = findDuplicates(items, { item, same -> hash(source, item, same) }) { done, total ->
                    // Mehrere Dateien laufen gleichzeitig, eine ältere Meldung darf den Stand nicht zurücksetzen.
                    _state.update { it.copy(doneBytes = maxOf(done, it.doneBytes), totalBytes = total) }
                }.copy(skippedFolders = skippedFolders)
                _state.update {
                    it.copy(
                        screen = Screen.RESULTS, result = result,
                        // Gleiche Dokumente liegen oft mit Absicht in mehreren Ordnern. Da wählt der Nutzer selbst.
                        selected = if (source.files) emptySet() else defaultSelection(result.groups),
                    )
                }
                if (!visible) {
                    val count = result.groups.size
                    ScanService.notifyDone(
                        app,
                        text(R.string.scan_done),
                        if (count == 0) text(R.string.no_duplicates) else plural(R.plurals.groups_found, count),
                    )
                }
            }
        }
    }

    fun toggleItem(key: String) = _state.update {
        if (it.busy) it else it.copy(selected = toggle(it.result?.groups.orEmpty(), it.selected, key))
    }

    fun selectAll() = _state.update {
        if (it.busy) it else it.copy(selected = defaultSelection(it.result?.groups.orEmpty()))
    }

    fun selectNone() = _state.update { if (it.busy) it else it.copy(selected = emptySet()) }

    fun deleteSelected() {
        val before = _state.value
        val groups = before.result?.groups ?: return
        if (before.busy || before.selected.isEmpty()) return
        _state.update { it.copy(busy = true) }
        nas?.patient = false
        scope.launch {
            guarded {
                val items = safeToDelete(groups, before.selected, current(before.source, groups))
                if (items.isEmpty()) {
                    _state.update {
                        it.copy(busy = false, message = text(R.string.files_changed))
                    }
                } else if (before.source == Source.PHONE) {
                    val batch = items.take(PhoneGallery.MAX_TRASH)
                    pendingTrash = batch.mapTo(mutableSetOf()) { it.key }
                    _state.update { it.copy(trashRequest = phone.trashRequest(batch)) }
                } else {
                    val deleted = when (before.source) {
                        Source.PHONE_FILES -> phoneFiles.trash(items)
                        Source.NAS_FILES -> nasOrThrow().deleteFiles(items)
                        else -> nasOrThrow().delete(items)
                    }
                    finishDelete(deleted, before.selected.size)
                }
            }
        }
    }

    fun trashRequestShown() = _state.update { it.copy(trashRequest = null) }

    fun trashAnswered(accepted: Boolean) {
        val asked = pendingTrash
        pendingTrash = emptySet()
        if (accepted) {
            finishDelete(asked, _state.value.selected.size)
        } else {
            _state.update { it.copy(busy = false, message = text(R.string.nothing_deleted)) }
        }
    }

    private fun finishDelete(deleted: Set<String>, wanted: Int) = _state.update {
        it.copy(
            busy = false,
            result = it.result?.without(deleted),
            selected = it.selected - deleted,
            message = if (deleted.size == wanted) {
                plural(R.plurals.deleted, wanted)
            } else {
                text(R.string.deleted_partly, deleted.size, wanted)
            },
        )
    }

    suspend fun thumbnail(item: MediaItem): Bitmap? {
        val key = "${item.area}/${item.key}"
        thumbnails.get(key)?.let { return it }
        val bitmap = when (_state.value.source) {
            Source.PHONE -> phone.thumbnail(item)
            Source.NAS -> nas?.thumbnail(item)
            else -> null
        }
        return bitmap?.also { thumbnails.put(key, it) }
    }

    private suspend fun list(source: Source, onCount: (Int) -> Unit): List<MediaItem> = when (source) {
        Source.PHONE -> phone.list()
        Source.PHONE_FILES -> phoneFiles.list()
        else -> nasOrThrow().list(onCount)
    }

    /** Der Stand direkt vor dem Löschen. Auf dem NAS reicht bei Dateien der Blick auf die betroffenen. */
    private suspend fun current(source: Source, groups: List<DuplicateGroup>): List<MediaItem> =
        if (source == Source.NAS_FILES) nasOrThrow().filesNow(groups.flatMap { it.items }) else list(source) {}

    /** Liest nur, was noch nicht bekannt ist. */
    private suspend fun hash(source: Source, item: MediaItem, sameSize: List<MediaItem>): String? = when (source) {
        Source.PHONE -> cached("${phoneKey(item)}|${phone.readsLocation}") { phone.hash(item) }
        Source.PHONE_FILES -> cached(phoneKey(item)) { phoneFiles.hash(item) }
        Source.NAS -> nasOrThrow().let { client ->
            // Prüfsummen verschiedener Verfahren sind nie gleich. Gibt es aus einem früheren Scan SHA-256,
            // braucht die ganze Gruppe SHA-256.
            if (sameSize.any { known(photoKey(client, it)) != null }) {
                cached(photoKey(client, item)) { client.sha256(item) }
            } else {
                cached(photoKey(client, item)?.plus("|md5")) { client.md5(item) }
            }
        }
        Source.NAS_FILES -> nasOrThrow().let { client ->
            cached("${client.base}|file|${item.key}|${item.size}|${item.time}") { client.fileHash(item) }
        }
    }

    // Die Version ändert sich, wenn Android den Medienspeicher neu aufbaut und die Nummern neu vergibt.
    private fun phoneKey(item: MediaItem) =
        "phone|${MediaStore.getVersion(app)}|${item.key}|${item.size}|${item.generation}"

    /** Der thumbKey ändert sich, sobald Synology eine geänderte Datei neu einliest. Ohne ihn wird nichts gespeichert. */
    private fun photoKey(client: Synology, item: MediaItem): String? {
        if (item.thumbKey.isEmpty()) return null
        // Diese Namen stehen seit der ersten Version so im Speicher.
        val area = if (item.area == Area.NAS_PERSONAL) "Mein Bereich" else "Geteilter Bereich"
        return "${client.base}|$area|${item.id}|${item.size}|${item.time}|${item.thumbKey}"
    }

    private suspend fun known(key: String?): String? =
        key?.let { withContext(Dispatchers.IO) { hashes.get(it) } }

    private suspend fun cached(key: String?, compute: suspend () -> String?): String? =
        known(key) ?: compute()?.also { if (key != null) withContext(Dispatchers.IO) { hashes.put(key, it) } }

    private fun nasOrThrow() = nas ?: throw SessionExpired()

    /** Zeigt Fehler an, statt abzustürzen, und schickt bei abgelaufener Sitzung zur Anmeldung. */
    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SessionExpired) {
            nas = null
            notifyFailure(e.text())
            _state.update {
                it.copy(screen = Screen.LOGIN, busy = false, signedIn = false, result = null, message = e.text())
            }
        } catch (e: IOException) {
            failed(e.text())
        } catch (_: JSONException) {
            failed(text(R.string.unexpected_answer))
        }
    }

    private fun failed(reason: String) {
        notifyFailure(reason)
        _state.update {
            it.copy(
                screen = if (it.screen == Screen.SCAN || it.screen == Screen.FOLDERS) Screen.HOME else it.screen,
                busy = false,
                message = reason,
            )
        }
    }

    private fun notifyFailure(reason: String) {
        if (_state.value.screen == Screen.SCAN && !visible) {
            ScanService.notifyDone(app, text(R.string.scan_interrupted), text(R.string.scan_failed, reason))
        }
    }

    private fun IOException.text(): String = when (this) {
        is ConnectException, is SocketTimeoutException, is UnknownHostException ->
            text(R.string.nas_unreachable)
        is UserError -> app.getString(text, *args)
        else -> text(R.string.connection_failed, message.orEmpty())
    }

    private fun text(@StringRes id: Int, vararg args: Any): String = app.getString(id, *args)

    private fun plural(@PluralsRes id: Int, count: Int): String = app.resources.getQuantityString(id, count, count)
}
