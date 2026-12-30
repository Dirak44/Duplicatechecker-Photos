package io.github.dirak44.duplicatechecker.data

import java.net.URI
import java.net.URISyntaxException

private const val DSM_HTTPS_PORT = 5001

/**
 * Macht aus einer Eingabe wie «192.168.0.10» die Adresse «https://192.168.0.10:5001».
 * Unverschlüsseltes http ist nicht erlaubt, weil sonst das Passwort lesbar übertragen würde.
 */
fun parseNasAddress(input: String): String {
    val text = input.trim().trimEnd('/')
    require(text.isNotEmpty()) { "Bitte gib die Adresse deines NAS ein." }
    require(!text.startsWith("http://", ignoreCase = true)) {
        "Nur https ist erlaubt, damit dein Passwort verschlüsselt übertragen wird."
    }
    val uri = try {
        URI(if ("://" in text) text else "https://$text")
    } catch (_: URISyntaxException) {
        null
    }
    require(uri?.host != null && uri.scheme.equals("https", ignoreCase = true) && uri.userInfo == null) {
        "Diese Adresse ist ungültig. Beispiel: 192.168.0.10"
    }
    // Eine blosse Adresse meint den DSM-Port, eine ausgeschriebene https-Adresse den üblichen Port 443.
    val port = if (uri.port > 0) uri.port else if ("://" in text) 443 else DSM_HTTPS_PORT
    return "https://${uri.host}:$port"
}
