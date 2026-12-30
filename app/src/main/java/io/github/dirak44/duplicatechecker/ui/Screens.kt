package io.github.dirak44.duplicatechecker.ui

import android.content.res.Resources
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.dirak44.duplicatechecker.R
import io.github.dirak44.duplicatechecker.data.Update

@Composable
fun HomeScreen(state: UiState, onScan: (Source) -> Unit, onUpdate: () -> Unit, model: AppModel) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(stringResource(R.string.home_title), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.home_text), color = MaterialTheme.colorScheme.onSurfaceVariant)
        state.update?.let { UpdateCard(it, state.updateBytes, onUpdate) }
        SourceCard(stringResource(R.string.phone_title), stringResource(R.string.phone_text)) {
            Button(onClick = { onScan(Source.PHONE) }) { Text(stringResource(R.string.scan_media)) }
            FilesButton { onScan(Source.PHONE_FILES) }
        }
        SourceCard(
            title = stringResource(R.string.nas_title),
            text = if (state.signedIn) {
                stringResource(R.string.nas_signed_in, state.user)
            } else {
                stringResource(R.string.nas_text)
            },
        ) {
            Button(onClick = { onScan(Source.NAS) }) { Text(stringResource(R.string.scan_media)) }
            FilesButton { onScan(Source.NAS_FILES) }
            if (state.signedIn) TextButton(onClick = model::logout) { Text(stringResource(R.string.sign_out)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.version, state.version),
                Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = { model.checkForUpdate(asked = true) }) { Text(stringResource(R.string.update_check)) }
        }
    }
}

@Composable
private fun UpdateCard(update: Update, bytes: Long?, onInstall: () -> Unit) {
    val context = LocalContext.current
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.update_title), style = MaterialTheme.typography.titleLarge)
            if (bytes == null) {
                Text(stringResource(R.string.update_text, update.build, Formatter.formatShortFileSize(context, update.size)))
                Button(onClick = onInstall) { Text(stringResource(R.string.update_install)) }
            } else {
                LinearProgressIndicator({ bytes.toFloat() / update.size }, Modifier.fillMaxWidth())
                Text(stringResource(R.string.update_loading))
            }
        }
    }
}

@Composable
fun FoldersScreen(state: UiState, model: AppModel) {
    val folders = state.folders
    Column(Modifier.fillMaxSize().padding(vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.folders_title), style = MaterialTheme.typography.headlineMedium)
            Text(stringResource(R.string.folders_text), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (folders == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (folders?.isEmpty() == true) Text(stringResource(R.string.folders_none))
        }
        LazyColumn(Modifier.weight(1f)) {
            items(folders.orEmpty()) { path ->
                val chosen = path in state.chosenFolders
                Row(
                    Modifier.fillMaxWidth()
                        .toggleable(chosen, role = Role.Checkbox) { model.toggleFolder(path) }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(chosen, onCheckedChange = null)
                    Text(path.removePrefix("/"))
                }
            }
        }
        Button(
            onClick = model::scanFolders,
            enabled = folders != null && state.chosenFolders.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        ) { Text(stringResource(R.string.folders_scan)) }
    }
}

@Composable
private fun FilesButton(onClick: () -> Unit) {
    OutlinedButton(
        onClick,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
    ) { Text(stringResource(R.string.scan_files)) }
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
            title = { Text(stringResource(R.string.certificate_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.certificate_text, certificate.subject, certificate.validUntil,
                        certificate.fingerprint.uppercase().chunked(4).joinToString(" "),
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onCertificate(true)
                    onLogin(address, user, password, otp)
                }) { Text(stringResource(R.string.certificate_trust)) }
            },
            dismissButton = { TextButton(onClick = { onCertificate(false) }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.login_title), style = MaterialTheme.typography.headlineMedium)
        Text(
            stringResource(R.string.login_text),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            address, { address = it }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.login_address)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        OutlinedTextField(
            user, { user = it }, Modifier.fillMaxWidth().semantics { contentType = ContentType.Username },
            label = { Text(stringResource(R.string.login_user)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        )
        OutlinedTextField(
            // Sichtbar darf das Feld umbrechen, ein Zeilenumbruch gehört aber nie zum Passwort.
            password, { password = it.filterNot { c -> c == '\n' || c == '\r' } }, Modifier.fillMaxWidth().semantics { contentType = ContentType.Password },
            label = { Text(stringResource(R.string.login_password)) }, singleLine = !showPassword,
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(onClick = { showPassword = !showPassword }) {
                    Text(stringResource(if (showPassword) R.string.hide else R.string.show))
                }
            },
            supportingText = { Text(pluralStringResource(R.plurals.characters, password.length, password.length)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        OutlinedTextField(
            otp, { otp = it.filter(Char::isDigit) }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.login_otp)) }, singleLine = true,
            supportingText = { Text(stringResource(R.string.login_otp_hint)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        state.loginError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(
            onClick = { onLogin(address, user, password, otp) },
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(if (state.busy) R.string.login_busy else R.string.login_button)) }
    }
}

@Composable
fun ScanScreen(state: UiState, onCancel: () -> Unit) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text(stringResource(R.string.scan_running), style = MaterialTheme.typography.headlineMedium)
        Text(foundText(LocalResources.current, state))
        if (state.totalBytes > 0) {
            LinearProgressIndicator(
                progress = { state.doneBytes.toFloat() / state.totalBytes },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                stringResource(
                    R.string.scan_comparing,
                    Formatter.formatShortFileSize(context, state.doneBytes),
                    Formatter.formatShortFileSize(context, state.totalBytes),
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (state.waiting) {
            Text(stringResource(R.string.scan_waiting), color = MaterialTheme.colorScheme.error)
        }
        Text(
            stringResource(R.string.scan_background),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
    }
}

/** Auch für die Benachrichtigung während des Scans. */
fun foundText(resources: Resources, state: UiState): String =
    resources.getQuantityString(
        if (state.source.files) R.plurals.found_files else R.plurals.found_media, state.found, state.found,
    )
