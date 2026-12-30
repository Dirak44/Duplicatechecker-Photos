package io.github.dirak44.duplicatechecker.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

@Composable
fun HomeScreen(state: UiState, onPhone: () -> Unit, onNas: () -> Unit, onLogout: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Duplikate finden", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Findet Fotos und Videos mit exakt gleichem Inhalt. Von jedem bleibt immer mindestens eines erhalten.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SourceCard(
            title = "Handy-Galerie",
            text = "Alle Fotos und Videos auf diesem Handy. Fotos, die nur in der Google-Cloud liegen, sind nicht dabei.",
        ) {
            Button(onClick = onPhone) { Text("Handy scannen") }
        }
        SourceCard(
            title = "Synology Photos",
            text = if (state.signedIn) "Angemeldet als ${state.user}." else "Alle Fotos und Videos auf deinem NAS.",
        ) {
            Button(onClick = onNas) { Text(if (state.signedIn) "NAS scannen" else "Beim NAS anmelden") }
            if (state.signedIn) TextButton(onClick = onLogout) { Text("Abmelden") }
        }
    }
}

@Composable
private fun SourceCard(title: String, text: String, actions: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
            actions()
        }
    }
}

@Composable
fun LoginScreen(
    state: UiState,
    onLogin: (address: String, user: String, password: String, otp: String) -> Unit,
    onCertificate: (accept: Boolean) -> Unit,
) {
    var address by rememberSaveable { mutableStateOf(state.address) }
    var user by rememberSaveable { mutableStateOf(state.user) }
    // Passwort und Code absichtlich nicht im gespeicherten Zustand ablegen.
    var password by remember { mutableStateOf("") }
    var otp by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    state.certificate?.let { certificate ->
        AlertDialog(
            onDismissRequest = { onCertificate(false) },
            title = { Text("Zertifikat bestätigen") },
            text = {
                Text(
                    "Android kann die Identität dieses NAS nicht prüfen. Das ist normal, wenn du es über seine " +
                        "IP-Adresse erreichst oder das Zertifikat abgelaufen ist. Vertraue ihm nur in deinem eigenen " +
                        "Netzwerk.\n\nName: ${certificate.subject}\nGültig bis: ${certificate.validUntil}\n" +
                        "SHA-256: ${certificate.fingerprint.uppercase().chunked(4).joinToString(" ")}",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onCertificate(true)
                    onLogin(address, user, password, otp)
                }) { Text("Vertrauen und anmelden") }
            },
            dismissButton = { TextButton(onClick = { onCertificate(false) }) { Text("Abbrechen") } },
        )
    }

    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Beim NAS anmelden", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Mit deinem Benutzer für Synology Photos. Das Passwort wird nicht gespeichert.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            address, { address = it }, Modifier.fillMaxWidth(),
            label = { Text("Adresse, z. B. 192.168.0.10") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        OutlinedTextField(
            user, { user = it }, Modifier.fillMaxWidth().semantics { contentType = ContentType.Username },
            label = { Text("Benutzer") }, singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        )
        OutlinedTextField(
            // Sichtbar darf das Feld umbrechen, ein Zeilenumbruch gehört aber nie zum Passwort.
            password, { password = it.filterNot { c -> c == '\n' || c == '\r' } }, Modifier.fillMaxWidth().semantics { contentType = ContentType.Password },
            label = { Text("Passwort") }, singleLine = !showPassword,
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(onClick = { showPassword = !showPassword }) {
                    Text(if (showPassword) "Verbergen" else "Anzeigen")
                }
            },
            supportingText = { Text("${password.length} Zeichen") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        OutlinedTextField(
            otp, { otp = it.filter(Char::isDigit) }, Modifier.fillMaxWidth(),
            label = { Text("2FA-Code, falls eingeschaltet") }, singleLine = true,
            supportingText = { Text("Der 6-stellige Code aus deiner Authenticator-App") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        state.loginError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(
            onClick = { onLogin(address, user, password, otp) },
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (state.busy) "Anmeldung läuft …" else "Anmelden und scannen") }
    }
}

@Composable
fun ScanScreen(state: UiState, onCancel: () -> Unit) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text("Scan läuft", style = MaterialTheme.typography.headlineMedium)
        Text("${state.found} Fotos und Videos gefunden")
        if (state.totalBytes > 0) {
            LinearProgressIndicator(
                progress = { state.doneBytes.toFloat() / state.totalBytes },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Gleich grosse Dateien vergleichen: ${Formatter.formatShortFileSize(context, state.doneBytes)} von " +
                    Formatter.formatShortFileSize(context, state.totalBytes),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (state.waiting) {
            Text("Verbindung unterbrochen, neuer Versuch läuft …", color = MaterialTheme.colorScheme.error)
        }
        Text(
            "Du kannst die App verlassen, der Scan läuft im Hintergrund weiter. Eine Benachrichtigung zeigt den Fortschritt.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = onCancel) { Text("Abbrechen") }
    }
}
