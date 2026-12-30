# Duplicatechecker Photos

Android-App (ab Android 11), die doppelte Fotos, Videos und andere Dateien findet und löscht.

Hell oder dunkel und die Sprache (Deutsch, Englisch, Französisch, Italienisch) richten sich nach dem System.
Andere Systemsprachen zeigen Englisch.

| Quelle | Anmeldung | Löschen |
|---|---|---|
| Handy-Galerie | keine, nur Zugriff auf Fotos und Videos | Papierkorb von Android, 30 Tage wiederherstellbar |
| Handy-Dateien | keine, nur Zugriff auf alle Dateien | Papierkorb von Android, 30 Tage wiederherstellbar |
| Synology Photos | Adresse, Benutzer, Passwort, bei Bedarf 2FA-Code | direkt auf dem NAS, wiederherstellbar nur mit eingeschaltetem Papierkorb |
| NAS-Dateien (File Station) | wie Synology Photos, danach Ordner wählen | direkt auf dem NAS, wiederherstellbar nur mit eingeschaltetem Papierkorb |

## So arbeitet die App

- Als Duplikat gilt nur exakt gleicher Inhalt (Grösse und Prüfsumme der ganzen Datei). Ähnliche Bilder oder verkleinerte Kopien erkennt sie nicht.
- Nur Dateien mit gleicher Grösse werden verglichen. Auf dem NAS rechnet File Station die Prüfsummen (MD5) selbst.
  Fotos unter 1 MB lädt die App herunter, ebenso alle Fotos, wenn der Benutzer kein Recht auf File Station hat.
- Vorgeschlagen wird, die älteste Datei zu behalten. Mindestens eine Kopie bleibt immer.
- Bei Dateien ist anfangs nichts ausgewählt, weil dieselbe Datei an mehreren Orten nötig sein kann.
- Nicht gescannt werden versteckte Dateien, auf dem Handy der Ordner `Android` (Daten anderer Apps, etwa WhatsApp)
  und auf dem NAS Papierkorb, Schnappschüsse und `homes`, falls `home` vorhanden ist.
- Direkt vor dem Löschen prüft sie nochmals, ob die behaltene Kopie noch vorhanden ist.
- Eigener und geteilter Bereich auf dem NAS werden getrennt verglichen, ebenso Handy und NAS.

## Scan im Hintergrund

- Der Scan läuft weiter, wenn man die App verlässt oder wegwischt. Eine Benachrichtigung zeigt Fortschritt und Ende.
- Android erlaubt das ab Version 15 höchstens 6 Stunden pro Tag.
- Prüfsummen bleiben gespeichert. Ein neuer Scan liest nur, was neu oder geändert ist.
- Das Ergebnis selbst liegt nur im Arbeitsspeicher. Beendet Android die App, braucht es Anmeldung und Scan erneut.

## Updates

Die App fragt beim Start GitHub nach dem neusten Release und bietet ihn auf der Startseite an. Sie prüft die
Prüfsumme des Downloads, Android zusätzlich die Unterschrift. Installiert wird erst nach Bestätigung.
Die Testversion (`.debug`) sucht keine Updates.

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
