# Duplicatechecker Photos

Android-App (ab Android 11), die doppelte Fotos und Videos findet und löscht.

| Quelle | Anmeldung | Löschen |
|---|---|---|
| Handy-Galerie | keine, nur Zugriff auf Fotos und Videos | Papierkorb von Android, 30 Tage wiederherstellbar |
| Synology Photos | Adresse, Benutzer, Passwort, bei Bedarf 2FA-Code | direkt auf dem NAS, wiederherstellbar nur mit eingeschaltetem Papierkorb |

## So arbeitet die App

- Als Duplikat gilt nur exakt gleicher Inhalt (SHA-256). Ähnliche Bilder oder verkleinerte Kopien erkennt sie nicht.
- Dateien mit gleicher Grösse werden ganz gelesen, beim NAS also heruntergeladen.
- Vorgeschlagen wird, die älteste Datei zu behalten. Mindestens eine Kopie bleibt immer.
- Direkt vor dem Löschen prüft sie nochmals, ob die behaltene Kopie noch vorhanden ist.
- Eigener und geteilter Bereich auf dem NAS werden getrennt verglichen, ebenso Handy und NAS.

## Scan im Hintergrund

- Der Scan läuft weiter, wenn man die App verlässt oder wegwischt. Eine Benachrichtigung zeigt Fortschritt und Ende.
- Android erlaubt das ab Version 15 höchstens 6 Stunden pro Tag.
- Prüfsummen vom NAS bleiben gespeichert. Ein neuer Scan lädt nur, was noch fehlt.
- Das Ergebnis selbst liegt nur im Arbeitsspeicher. Beendet Android die App, braucht es Anmeldung und Scan erneut.

## Google Fotos

Google lässt fremde Apps seit April 2025 nicht mehr auf die ganze Mediathek zugreifen und bietet kein Löschen an
([Quelle](https://developers.google.com/photos/support/updates)). Die App sieht darum nur Dateien auf dem Handy.
Kopien in der Google-Cloud können nach dem Löschen bestehen bleiben.

## Sicherheit

- Verbindung zum NAS nur über https. Ein Zertifikat, dem Android nicht vertraut, muss man einmal bestätigen.
  Danach akzeptiert die App für diese Adresse genau dieses Zertifikat.
- Passwort und Sitzung werden nicht gespeichert, nur Adresse, Benutzername und Fingerabdruck des Zertifikats.
- Synology dokumentiert die Schnittstelle von Synology Photos nicht offiziell. Ein Update von DSM kann sie ändern.

## Bauen

Braucht das Android SDK 37.2 und Java 17 oder neuer.

```
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

GitHub baut bei jedem Push eine APK: **Actions > APK bauen > Lauf öffnen > Artifacts**.

Ohne hinterlegten Schlüssel ist das die Testversion. Jeder Bau ist dann anders unterschrieben, die alte Version muss
also zuerst deinstalliert werden. Mit den Secrets `KEYSTORE_BASE64` und `KEYSTORE_PASSWORD` (PKCS12, Alias
`duplicatechecker`) entsteht die signierte App. Sie lässt sich als Update installieren und erscheint unter **Releases**.
