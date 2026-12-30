package io.github.dirak44.duplicatechecker.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dirak44.duplicatechecker.DuplicateApp
import io.github.dirak44.duplicatechecker.R
import io.github.dirak44.duplicatechecker.ScanService
import io.github.dirak44.duplicatechecker.data.PhoneFiles
import io.github.dirak44.duplicatechecker.data.PhoneGallery

class MainActivity : ComponentActivity() {
    private val model get() = (application as DuplicateApp).model

    override fun onStart() {
        super.onStart()
        model.visible = true
    }

    override fun onStop() {
        model.visible = false
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AppTheme {
                val state by model.state.collectAsStateWithLifecycle()
                App(state, model)
            }
        }
    }
}

@Composable
private fun App(state: UiState, model: AppModel) {
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }

    val galleryPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        if (PhoneGallery.hasFullAccess(context)) {
            model.startScan(Source.PHONE)
        } else {
            model.show(R.string.gallery_permission)
        }
    }
    var nasSource by rememberSaveable { mutableStateOf(Source.NAS) }
    val networkPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) model.openNas(nasSource) else model.show(R.string.network_permission)
    }
    val trash = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        model.trashAnswered(it.resultCode == Activity.RESULT_OK)
    }

    var explainFiles by rememberSaveable { mutableStateOf(false) }
    val filesPermission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (PhoneFiles.hasAccess()) {
            model.startScan(Source.PHONE_FILES)
        } else {
            model.show(R.string.files_permission_missing)
        }
    }
    if (explainFiles) {
        AlertDialog(
            onDismissRequest = { explainFiles = false },
            title = { Text(stringResource(R.string.files_permission_title)) },
            text = { Text(stringResource(R.string.files_permission_text)) },
            confirmButton = {
                TextButton(onClick = {
                    explainFiles = false
                    filesPermission.launch(
                        Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.fromParts("package", context.packageName, null),
                        ),
                    )
                }) { Text(stringResource(R.string.files_permission_open)) }
            },
            dismissButton = {
                TextButton(onClick = { explainFiles = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    // Android verlangt diese Erlaubnis einmal, bevor die App ihre Updates installieren darf.
    val installPermission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) model.installUpdate()
    }

    // Ohne Erlaubnis läuft der Scan auch, nur die Benachrichtigung fehlt.
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // Die erste Benachrichtigung hat Android vor der Erlaubnis verschluckt.
        if (granted && model.state.value.screen == Screen.SCAN) ScanService.start(context)
    }
    LaunchedEffect(state.screen) {
        if (state.screen == Screen.SCAN && Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    LaunchedEffect(state.trashRequest) {
        state.trashRequest?.let {
            model.trashRequestShown()
            trash.launch(IntentSenderRequest.Builder(it.intentSender).build())
        }
    }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            model.messageShown()
        }
    }
    // Während des Scans verlässt «Zurück» nur die App. Abbrechen geht über den Knopf.
    BackHandler(enabled = state.screen != Screen.HOME && state.screen != Screen.SCAN, onBack = model::back)

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (state.screen) {
                Screen.HOME -> HomeScreen(
                    state = state,
                    onScan = { source ->
                        when {
                            source == Source.PHONE && !PhoneGallery.hasFullAccess(context) ->
                                galleryPermission.launch(PhoneGallery.permissions())
                            source == Source.PHONE_FILES && !PhoneFiles.hasAccess() -> explainFiles = true
                            !source.onNas -> model.startScan(source)
                            Build.VERSION.SDK_INT >= 37 -> {
                                nasSource = source
                                networkPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                            }
                            else -> model.openNas(source)
                        }
                    },
                    onUpdate = {
                        if (context.packageManager.canRequestPackageInstalls()) {
                            model.installUpdate()
                        } else {
                            installPermission.launch(
                                Intent(
                                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.fromParts("package", context.packageName, null),
                                ),
                            )
                        }
                    },
                    model = model,
                )
                Screen.LOGIN -> LoginScreen(state, model::login, model::answerCertificate)
                Screen.FOLDERS -> FoldersScreen(state, model)
                Screen.SCAN -> ScanScreen(state, model::back)
                Screen.RESULTS -> ResultsScreen(state, model)
            }
        }
    }
}
