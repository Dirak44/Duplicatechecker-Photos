package io.github.dirak44.duplicatechecker.ui

import android.Manifest
import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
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
import io.github.dirak44.duplicatechecker.data.PhoneGallery

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AppTheme {
                val state by model.state.collectAsStateWithLifecycle()
                // Ein langer Scan soll nicht abbrechen, weil der Bildschirm ausgeht.
                LaunchedEffect(state.screen) {
                    if (state.screen == Screen.SCAN) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }
                App(state, model)
            }
        }
    }
}

@Composable
private fun App(state: UiState, model: MainViewModel) {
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
    BackHandler(enabled = state.screen != Screen.HOME, onBack = model::back)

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
