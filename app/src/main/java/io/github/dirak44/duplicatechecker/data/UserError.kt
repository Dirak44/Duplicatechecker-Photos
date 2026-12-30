package io.github.dirak44.duplicatechecker.data

import androidx.annotation.StringRes
import java.io.IOException

/** Fehler mit einem Text für den Nutzer. Übersetzt wird er erst bei der Anzeige. */
open class UserError(@param:StringRes val text: Int, vararg val args: Any) : IOException("UserError $text")
