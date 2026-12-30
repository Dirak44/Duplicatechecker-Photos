package io.github.dirak44.duplicatechecker.ui

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.dirak44.duplicatechecker.data.DuplicateGroup
import io.github.dirak44.duplicatechecker.data.MediaItem
import io.github.dirak44.duplicatechecker.data.OtpRequired
import io.github.dirak44.duplicatechecker.data.PhoneGallery
import io.github.dirak44.duplicatechecker.data.ScanResult
import io.github.dirak44.duplicatechecker.data.SessionExpired
import io.github.dirak44.duplicatechecker.data.Synology
import io.github.dirak44.duplicatechecker.data.UntrustedCertificate
import io.github.dirak44.duplicatechecker.data.defaultSelection
import io.github.dirak44.duplicatechecker.data.findDuplicates
import io.github.dirak44.duplicatechecker.data.parseNasAddress
import io.github.dirak44.duplicatechecker.data.safeToDelete
import io.github.dirak44.duplicatechecker.data.toggle
import io.github.dirak44.duplicatechecker.data.without
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class Source { PHONE, NAS }

enum class Screen { HOME, LOGIN, SCAN, RESULTS }

data class UiState(
    val screen: Screen = Screen.HOME,
    val source: Source = Source.PHONE,
    val busy: Boolean = false,
    val message: String? = null,
    // NAS-Anmeldung
    val address: String = "",
    val user: String = "",
    val signedIn: Boolean = false,
    val otpNeeded: Boolean = false,
    val certificate: UntrustedCertificate? = null,
    // Scan
    val found: Int = 0,
    val doneBytes: Long = 0,
    val totalBytes: Long = 0,
    // Ergebnis
    val result: ScanResult? = null,
    val selected: Set<String> = emptySet(),
    /** Wartende Rückfrage von Android vor dem Löschen auf dem Handy. */
    val trashRequest: PendingIntent? = null,
) {
    val selectedItems: List<MediaItem>
        get() = result?.groups.orEmpty().flatMap(DuplicateGroup::items).filter { it.key in selected }
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("nas", Context.MODE_PRIVATE)
    private val phone = PhoneGallery(app)
    private var nas: Synology? = null
    private var scan: Job? = null
    private var pendingTrash: Set<String> = emptySet()
    private val thumbnails = LruCache<String, Bitmap>(200)

    private val _state = MutableStateFlow(
        UiState(address = prefs.getString("address", "").orEmpty(), user = prefs.getString("user", "").orEmpty()),
    )
    val state = _state.asStateFlow()

    fun messageShown() = _state.update { it.copy(message = null) }

    fun show(message: String) = _state.update { it.copy(message = message) }

    fun openNas() {
        if (_state.value.signedIn) startScan(Source.NAS) else _state.update { it.copy(screen = Screen.LOGIN) }
    }

    fun back() {
        // Während des Löschens nicht weg, sonst passt die Anzeige nicht mehr zum NAS.
        if (_state.value.busy && _state.value.screen == Screen.RESULTS) return
        scan?.cancel()
        _state.update {
            it.copy(screen = Screen.HOME, busy = false, otpNeeded = false, result = null, selected = emptySet())
        }
    }

    fun login(address: String, user: String, password: String, otp: String) {
        val base = try {
            parseNasAddress(address)
        } catch (e: IllegalArgumentException) {
            return show(e.message.orEmpty())
        }
        if (user.isBlank() || password.isEmpty()) return show("Bitte gib Benutzer und Passwort ein.")
        _state.update { it.copy(busy = true, address = address, user = user) }
        scan = viewModelScope.launch {
            try {
                val client = Synology(base, prefs.getString("cert:$base", null))
                client.login(user.trim(), password, otp)
                nas = client
                // Das Passwort wird bewusst nirgends gespeichert.
                prefs.edit { putString("address", address.trim()).putString("user", user.trim()) }
                _state.update { it.copy(busy = false, signedIn = true, otpNeeded = false) }
                startScan(Source.NAS)
            } catch (e: UntrustedCertificate) {
                _state.update { it.copy(busy = false, certificate = e) }
            } catch (e: OtpRequired) {
                _state.update { it.copy(busy = false, otpNeeded = true, message = e.message) }
            } catch (e: IOException) {
                _state.update { it.copy(busy = false, message = e.text()) }
            }
        }
    }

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
        _state.update { it.copy(signedIn = false, message = "Vom NAS abgemeldet.") }
        viewModelScope.launch { client?.logout() }
    }

    fun startScan(source: Source) {
        scan?.cancel()
        _state.update {
            it.copy(
                screen = Screen.SCAN, source = source, found = 0, doneBytes = 0, totalBytes = 0,
                result = null, selected = emptySet(), message = null,
            )
        }
        scan = viewModelScope.launch {
            guarded {
                val items = list(source) { n -> _state.update { it.copy(found = n) } }
                _state.update { it.copy(found = items.size) }
                val result = findDuplicates(items, { hash(source, it) }) { done, total ->
                    // Drei Dateien laufen gleichzeitig, eine ältere Meldung darf den Stand nicht zurücksetzen.
                    _state.update { it.copy(doneBytes = maxOf(done, it.doneBytes), totalBytes = total) }
                }
                _state.update {
                    it.copy(screen = Screen.RESULTS, result = result, selected = defaultSelection(result.groups))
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
        viewModelScope.launch {
            guarded {
                val items = safeToDelete(groups, before.selected, list(before.source) {})
                if (items.isEmpty()) {
                    _state.update {
                        it.copy(busy = false, message = "Die Dateien haben sich geändert. Bitte scanne neu.")
                    }
                } else if (before.source == Source.PHONE) {
                    val batch = items.take(PhoneGallery.MAX_TRASH)
                    pendingTrash = batch.mapTo(mutableSetOf()) { it.key }
                    _state.update { it.copy(trashRequest = phone.trashRequest(batch)) }
                } else {
                    val deleted = nasOrThrow().delete(items)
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
            _state.update { it.copy(busy = false, message = "Nichts gelöscht.") }
        }
    }

    private fun finishDelete(deleted: Set<String>, wanted: Int) = _state.update {
        it.copy(
            busy = false,
            result = it.result?.without(deleted),
            selected = it.selected - deleted,
            message = if (deleted.size == wanted) {
                if (wanted == 1) "1 Duplikat gelöscht." else "$wanted Duplikate gelöscht."
            } else {
                "${deleted.size} von $wanted Duplikaten gelöscht."
            },
        )
    }

    suspend fun thumbnail(item: MediaItem): Bitmap? {
        val key = "${item.area}/${item.key}"
        thumbnails.get(key)?.let { return it }
        val bitmap = if (_state.value.source == Source.PHONE) phone.thumbnail(item) else nas?.thumbnail(item)
        return bitmap?.also { thumbnails.put(key, it) }
    }

    private suspend fun list(source: Source, onCount: (Int) -> Unit): List<MediaItem> =
        if (source == Source.PHONE) phone.list() else nasOrThrow().list(onCount)

    private suspend fun hash(source: Source, item: MediaItem): String? =
        if (source == Source.PHONE) phone.hash(item) else nasOrThrow().hash(item)

    private fun nasOrThrow() = nas ?: throw SessionExpired()

    /** Zeigt Fehler an, statt abzustürzen, und schickt bei abgelaufener Sitzung zur Anmeldung. */
    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SessionExpired) {
            nas = null
            _state.update {
                it.copy(screen = Screen.LOGIN, busy = false, signedIn = false, result = null, message = e.message)
            }
        } catch (e: IOException) {
            _state.update {
                it.copy(
                    screen = if (it.screen == Screen.SCAN) Screen.HOME else it.screen,
                    busy = false,
                    message = e.text(),
                )
            }
        }
    }

    private fun IOException.text(): String = when (this) {
        is ConnectException, is SocketTimeoutException, is UnknownHostException ->
            "Das NAS ist nicht erreichbar. Prüfe Adresse und WLAN."
        else -> message ?: "Die Verbindung ist fehlgeschlagen."
    }
}
