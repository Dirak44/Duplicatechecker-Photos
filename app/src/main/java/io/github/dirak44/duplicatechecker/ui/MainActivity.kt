package io.github.dirak44.duplicatechecker.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dirak44.duplicatechecker.DuplicateApp
import io.github.dirak44.duplicatechecker.ScanService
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
            model.show("Erlaube in den Einstellungen den Zugriff auf alle Fotos und Videos, damit alles gescannt wird.")
        }
    }
    val networkPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) model.openNas() else model.show("Ohne Zugriff auf Geräte im Netzwerk ist das NAS nicht erreichbar.")
    }
    val trash = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        model.trashAnswered(it.resultCode == Activity.RESULT_OK)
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
    BackHandler(enabled = state.screen == Screen.LOGIN || state.screen == Screen.RESULTS, onBack = model::back)

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (state.screen) {
                Screen.HOME -> HomeScreen(
                    state = state,
                    onPhone = {
                        if (PhoneGallery.hasFullAccess(context)) {
                            model.startScan(Source.PHONE)
                        } else {
                            galleryPermission.launch(PhoneGallery.permissions())
                        }
                    },
                    onNas = {
                        if (Build.VERSION.SDK_INT >= 37) {
                            networkPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                        } else {
                            model.openNas()
                        }
                    },
                    onLogout = model::logout,
                )
                Screen.LOGIN -> LoginScreen(state, model::login, model::answerCertificate)
                Screen.SCAN -> ScanScreen(state, model::back)
                Screen.RESULTS -> ResultsScreen(state, model)
            }
        }
    }
}
