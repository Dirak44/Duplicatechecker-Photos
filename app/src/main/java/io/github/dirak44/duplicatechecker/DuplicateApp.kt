package io.github.dirak44.duplicatechecker

import android.app.Application
import io.github.dirak44.duplicatechecker.ui.AppModel

class DuplicateApp : Application() {
    /** Gehört zur App statt zum Bildschirm, damit ein Scan weiterläuft, wenn man die App verlässt. */
    val model by lazy { AppModel(this) }
}
