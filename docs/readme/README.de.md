<div align="center">

<img src="../images/mingji-icon.png" alt="Mingji-App-Symbol" width="80" />

# Mingji 明迹

Sieh, was Apps im Vorder- und Hintergrund tun, und entscheide, ob du sie behältst, einschränkst, deaktivierst oder deinstallierst.
<br>Für Android-Nutzer, die eine einmalige Einrichtung von Drahtlos-Debugging akzeptieren: kein Root und kein Computer, die Aufzeichnungen bleiben auf deinem Smartphone.

**[APK herunterladen](https://github.com/libai4hao/Mingji/releases/latest)**

<sub>Android 11 oder neuer · ARM64 · APK ca. 6 MB · <a href="../../LICENSE">Apache 2.0</a></sub>

[简体中文](../../README.md) · [English](README.en.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · [Español](README.es.md) · **Deutsch** · [Français](README.fr.md) · [हिन्दी](README.hi.md) · [Bahasa Indonesia](README.id.md) · [Português (Brasil)](README.pt-BR.md) · [Русский](README.ru.md)

<sub>Die Sprachlinks oben führen zu README-Übersetzungen; die App-Oberfläche unterstützt nur Chinesisch und Englisch.</sub>

</div>

> **Dieses Repository ist ein persönlicher Build.** Es ist eine persönliche Abspaltung von [ybblab/Jiumi](https://github.com/ybblab/Jiumi), umbenannt in Mingji, mit eigenem Paketnamen `com.libai4hao.mingji` und einem selbst erzeugten Signaturzertifikat. Weder Paketname noch Signaturschlüssel stimmen mit dem Upstream-Jiumi oder früheren Builds überein, daher lässt sich keiner davon über einen anderen installieren oder aktualisieren. Der Link „APK herunterladen“ oben führt zu den [Releases dieses Repositorys](https://github.com/libai4hao/Mingji/releases/latest). Exportiere vor dem Wechsel von einem früheren Build zuerst deine Aufzeichnungen in der App: Beim Deinstallieren gehen die lokalen Überwachungsdaten und die Installationsdatei-Backups der aus Mingji gelöschten Apps verloren (was du noch willst, stelle vorher unter Apps › Uninstalled wieder her), exportierte Dateien bleiben dort, wo du sie gespeichert hast.

> Diese Seite ist eine Übersetzung der englischen Fassung.

> Hinweis zu neueren Änderungen: „Für alle Nutzer deinstallieren“ erscheint nur im Expertenmodus; häufige Lesezugriffe auf die App-Liste werden unter „Beachtung“ standardmäßig eingeklappt; vor dem Wechsel zwischen Builds zuerst die Daten exportieren.

## Die App im Überblick

<p align="center">
  <a href="../images/monitor.en.png"><img src="../images/monitor.en.png" width="196" alt="30 Tage Aktivität mit Heatmap" /></a>&nbsp;
  <a href="../images/monitor-week.en.png"><img src="../images/monitor-week.en.png" width="196" alt="7-Tage-Verlauf mit Heatmap" /></a>&nbsp;
  <a href="../images/by-app.en.png"><img src="../images/by-app.en.png" width="196" alt="Apps nach Zugriffen und Hintergrundaktivität sortiert" /></a>&nbsp;
  <a href="../images/app-detail.en.png"><img src="../images/app-detail.en.png" width="196" alt="Aktivitätskurve einer App über 30 Tage" /></a>
</p>

<p align="center">
  <a href="../images/timeline.en.png"><img src="../images/timeline.en.png" width="196" alt="Zeitachse der App-Aktivität" /></a>&nbsp;
  <a href="../images/by-type.en.png"><img src="../images/by-type.en.png" width="196" alt="Aktivität nach Typ gruppiert" /></a>&nbsp;
  <a href="../images/apps.en.png"><img src="../images/apps.en.png" width="196" alt="Apps nach Herkunft gruppiert" /></a>&nbsp;
  <a href="../images/connection.en.png"><img src="../images/connection.en.png" width="196" alt="Vier Startmethoden: drahtloses Debugging, Netzwerk-Debugging, Shizuku und Root" /></a>
</p>

<p align="center"><sub>Diese Ansichten zeigen Beispieldaten. Apps und Adressen sind erfunden. Tippe auf ein Bild, um es zu vergrößern.</sub></p>

## Funktionen

### Aktivität verstehen

| Funktion | Was du damit tun kannst |
| --- | --- |
| Aktivitätsübersicht | Sieh Gesamtzahl, Verlauf, Durchschnitt, Spitze und Hintergrundzugriffe für **Sitzung, heute, 7 Tage oder 30 Tage**. Tippe auf die Kurve oder wische darüber, um einen Zeitabschnitt abzulesen. Abschnitte ohne Überwachung und Einträge sind mit **No records** markiert. |
| Auffällige Aktivitäten | Erkenne mit der **Heatmap** auffällige Tage und Zeiten und prüfe Datenversand im Hintergrund, sensible Hintergrundaktivitäten, häufiges Lesen in kurzer Zeit und wiederholte Versuche nach einer Ablehnung. Häufiges Lesen der App-Liste und von Nutzungsdaten wird separat eingeklappt: keine Benachrichtigung und keine Färbung der Heatmap. |
| Rangliste nach App | Finde die aktivsten Apps nach allen Zugriffen oder nach Hintergrundzugriffen und vergleiche die abgerufenen Daten. Die Routinearbeit des Systems ist in einem eigenen Abschnitt eingeklappt. |
| App-Details | Verfolge eine einzelne App mit derselben Kurve. Tippe auf eine Datenart, um in Kurve und Zeitachse nur diese anzuzeigen. Im App-Profil siehst du, was das Telefon über die App meldet. |
| Aktivitätsprotokoll | Sieh dir **56 Zugriffsarten in 12 Gruppen** an, darunter Standort, Zwischenablage und Gerätekennungen. Zeige die Einträge nach Zeit, App oder Typ an und filtere sie nach Hintergrundaktivitäten. |
| Netzwerkaktivität | Sieh dir pro App die Verbindungsadressen und verfügbaren Messwerte zum Datenverkehr an. Bei aktiver Domainerfassung zeigen Verbindungen zusätzlich die zugehörige Domain an. |
| Systemverlauf | Öffne die App-Details, um die von Android gespeicherten Einträge und Gesamtzahlen zu Berechtigungszugriffen einzusehen. Dazu gehören auch einige Aktivitäten vor Beginn der Überwachung. |
| App-Profil | Öffne die App-Details, um zu sehen, was das Telefon über die App meldet: Version und SDK-Stufen, APK-Größe und Splits, Klartext-HTTP und Debug-fähig, gemeinsame Benutzer-ID, Fingerabdrücke der Signaturzertifikate (zum Kopieren antippen), Apps mit derselben UID oder demselben Signaturgeber, native Bibliotheken nach Architektur und die deklarierten Komponenten aller vier Arten. Nur was das Telefon meldet; lange Listen zeigen zunächst die ersten 20 Einträge. |
| Hintergrundbeschränkungen | In den App-Details siehst du, ob die App gerade läuft, und kannst sie bei Bedarf hart beenden; ordne sie dem Standby-Bucket „Restricted“ des Systems zu oder hebe das auf; hebe die Akku-Ausnahme auf oder stelle sie wieder her. Jede Änderung fragt vorher nach und liest den Zustand danach aus dem System zurück; aufheben lassen sich hier nur Einschränkungen, die Mingji selbst gesetzt hat. |
| App-Sortierung | Unter Settings › App management › App order sortierst du nach Name oder innerhalb jeder Gruppe nach Installations-, Deaktivierungs- oder Deinstallationszeit, neueste oder älteste zuerst. Apps mit unbekannter Zeit stehen am Ende. |
| Eine App exportieren | Exportiere aus den App-Details die Aufzeichnungen dieser einen App: dasselbe Archiv wie unter Settings › Logs › Export logs, zusätzlich `summary.md` (die Summen des Zeitfensters in einer Tabelle, mit einer Tabelle je Datenart und einer Tabelle der Prozess-Startgründe) und `app/profile.json` (was das Telefon über die App meldet). |

### Überwachung und Aufzeichnungen

| Funktion | Was du damit tun kannst |
| --- | --- |
| Überwachungs-Allowlist | Wähle unter **Settings › Monitoring › Monitoring allowlist** Apps, die nicht überwacht werden. Mingji legt für sie keine neuen Einträge an und blendet vorhandene aus. Nach dem Entfernen erscheinen sie wieder. Aktivität aus der Ausnahmezeit wird nicht nachgetragen. |
| Benachrichtigungen | Während der Überwachung zeigt eine Benachrichtigung die Laufzeit und eine Schaltfläche zum Beenden an. Unter **Settings › Notifications** kannst du sie abschalten. Beim Beenden wartet Mingji, bis der Monitor fertig ist; wird das nicht binnen 30 Sekunden bestätigt, nennt die Karte den Grund und bietet **End anyway** an. Mit **Show summary** zeigt sie **die Zugriffszahlen der Sitzung und wie viele davon im Hintergrund erfolgten**, ohne App-Namen. Mit **Attention alerts** erhältst du bei einer neu erkannten Auffälligkeit eine Benachrichtigung, einmal je App und Auffälligkeit pro Sitzung. Mit aktivierter Domainerfassung bleibt zusätzlich eine Domainerfassungs-Benachrichtigung sichtbar, die den aktuellen Status (Aufzeichnung oder pausiert) zeigt und über die sich die Erfassung beenden lässt; der Schalter hier betrifft sie nicht. |
| Protokollexport | Speichere unter **Settings › Logs › Export logs** die Einträge eines ausgewählten Zeitraums als ZIP-Archiv: die einzelnen Einträge, die Überwachungssitzungen, die Rohdaten-Tabellen und eine `summary.md` mit den Summen samt Startgründen der Prozesse. |

## Apps verwalten

Die Apps sind nach Installationsquelle gruppiert. Öffne die Details einer App, um ihre Aktivitäten zu prüfen und zu entscheiden, ob du etwas ändern möchtest. Du stößt die Verwaltungsaktionen an. Nach jeder Änderung liest Mingji den Zustand von Android erneut aus, um zu prüfen, ob die Änderung wirksam wurde. Wenn Android sie ablehnt, zeigt Mingji den Grund an.

<p align="center">
  <a href="../images/app-disable.en.png"><img src="../images/app-disable.en.png" width="250" alt="Website-Demo mit Bestätigung zum Deaktivieren einer App" /></a>&nbsp;
  <a href="../images/app-delete.en.png"><img src="../images/app-delete.en.png" width="250" alt="Website-Demo mit Bestätigung der Deinstallation und Hinweis zur Sicherung" /></a>&nbsp;
  <a href="../images/app-restore.en.png"><img src="../images/app-restore.en.png" width="250" alt="Website-Demo zum Wiederherstellen einer deinstallierten App oder Verwerfen ihrer Sicherung" /></a>
</p>

| Aktion | Was dabei passiert |
| --- | --- |
| Berechtigungen | Unter **Permissions** in den App-Details kannst du Berechtigungen einzeln aus- und einschalten. Mit dem Schalter **Manageable permissions** schaltest du alle auf einmal aus. Beim Wiedereinschalten stellt Mingji nur die Berechtigungen wieder her, die es selbst ausgeschaltet hat. Vom System gesperrte Berechtigungen werden als schreibgeschützt angezeigt. Eine Berechtigung, die das System zusammen mit einer anderen erteilt (wer den genauen Standort erhält, erhält auch den ungefähren), ist als „Granted through its group“ markiert; der Schalter in dieser Zeile ändert nur die ausdrückliche Erteilung. Die Schalter darunter unter System switches schalten App-Operationen einzeln aus oder wieder ein; manche Systeme lassen die Shell diese Operationen nicht ändern, dann meldet der Schalter, dass er nicht ausschalten konnte. |
| Berechtigungsübersicht | Unter Settings › App management › Permission overview siehst du nach Berechtigungsgruppe, welche Berechtigungen die Apps auf diesem Telefon deklarieren und wie viele davon erteilt sind. Die Ansicht ist schreibgeschützt; öffne eine App, um Berechtigungen auf ihrer eigenen Seite zu ändern. |
| Sonderzugriff | Unter Settings › App management › Special access stehen für „über anderen Apps anzeigen“, Systemeinstellungen ändern, Zugriff auf alle Dateien und Nutzungszugriff die Apps, die ausdrücklich gesetzt sind: erlaubte einzeln, abgelehnte oder ignorierte nur gezählt. Die Seite ist schreibgeschützt — geändert wird das in den Einstellungen des Systems — und was das Telefon nicht meldet, steht gesondert. |
| Änderungen hier | Unter Settings › App management › Changes made here stehen die Änderungen, die Mingji vorgenommen hat und die das System weiterhin als wirksam meldet, je eine Zeile: abgeschaltete Berechtigungen, abgeschalteter Sonderzugriff, ein auf „Restricted“ gesetzter Standby-Bucket und eine aufgehobene Akku-Ausnahme; Restore stellt eine davon wieder her. Netzwerkregeln stellst du unter Network access wieder her. |
| Netzwerkzugriff | Auf unterstützten Geräten kannst du den Netzwerkzugriff einer einzelnen App mit der Android-eigenen Firewall sperren oder wiederherstellen. Der VPN-Platz bleibt dabei frei. Der Schalter wird mit Angabe des Grundes gesperrt, wenn die App eine UID mit anderen Apps teilt, ein anderes Tool die Regel gesetzt hat oder Mingji nicht bestätigen kann, dass nur diese App betroffen ist. |
| App deaktivieren oder aktivieren | Die App wird nur für den aktuellen Benutzer deaktiviert, App und Daten bleiben erhalten. Unter **Apps › Disabled** kannst du die App wieder aktivieren. Deaktivierte Apps tragen ein Schneeflockensymbol. |
| Erneut aktiviert | Stellt Mingji fest, dass eine von ihm deaktivierte App wieder aktiv ist, erscheint **Re-enabled** in der Liste und in den App-Details. Der Zeitverlauf hält den Zeitpunkt der Erkennung fest. Wenn du **Settings › App management › Disable again when re-enabled** einschaltest, deaktiviert Mingji die App erneut. |
| Selbst installierte App deinstallieren | Gib zur Bestätigung den vollständigen Paketnamen ein. Vor der Deinstallation sichert Mingji die Basis-APK und alle vorhandenen Split-APKs. Unter **Apps › Uninstalled** kannst du versuchen, die App erneut zu installieren. Jede Sicherung hält Paketname, Version, Signaturzertifikat und die SHA-256 jedes APK fest; die Wiederherstellung prüft all das, und eine Sicherung von einem älteren Mingji oder eine nachträglich veränderte wird nicht installiert. **Bei der Deinstallation werden die App-Daten gelöscht. Die Sicherung enthält nur die Installationsdateien.** |
| Vorinstallierte App deinstallieren | Aktiviere **Allow uninstalling preinstalled apps** unter **Settings › App management**, um unterstützte vorinstallierte Apps nur für den aktuellen Benutzer zu deinstallieren; Werkskopie und Daten bleiben erhalten, Wiederherstellung über Apps › Uninstalled. Erst wenn zusätzlich **Expert mode** aktiv ist, erscheint unten „Für alle Benutzer deinstallieren…“: Das gemeinsame Paket wird entfernt, alle Benutzer- und Arbeitsprofil-Daten werden gelöscht und dies lässt sich auf dem Gerät nicht rückgängig machen (das Backup deckt nur den aktuellen Benutzer ab). Die Bestätigung zeigt den Umfang und verlangt den Paketnamen. |

Unter **Settings › App management** zeigt **Runs as**, mit welcher Benutzerkennung die Aktionen ausgeführt werden. Mit Root-Zugriff oder mit als Root gestartetem Shizuku werden das Deaktivieren und Aktivieren von Apps sowie das Deinstallieren und Wiederherstellen vorinstallierter Apps als Root ausgeführt. So kann Mingji auch System-Apps ändern, die der Shell-Benutzer auf dem Gerät nicht ändern darf. Beim drahtlosen Debugging und beim Netzwerk-Debugging erfolgen diese Aktionen als Shell-Benutzer. Wenn das Gerät Änderungen an einer System-App blockiert, zeigt Mingji den Grund an. Selbst installierte Apps deinstalliert und sichert die Shell. Das Deinstallieren betrifft nur den aktuellen Benutzer. Eine Kopie im Arbeitsprofil oder in einem zweiten Bereich bleibt erhalten.

Wichtige Systemkomponenten sind standardmäßig geschützt. Änderungen an einer Komponente, auf die das Smartphone angewiesen ist, können Systemfunktionen beeinträchtigen. Mingji warnt vor solchen Änderungen.

## Wie erkennt Mingji Hintergrundaktivitäten ohne Root-Zugriff?

Während Apps laufen, stellt Android Protokolle zu Berechtigungszugriffen, Verbindungstabellen, System-Traces und Ereignisprotokolle bereit. Der Mingji-Monitor liest die verfügbaren Systemsignale als **Shell-Benutzer**. Die App ordnet sie anhand von Regeln und speichert sie in einer Datenbank auf deinem Smartphone. Die Überwachung schleust keinen Code in andere Apps ein. Aktionen wie das Deaktivieren oder Deinstallieren von Apps, Entziehen von Berechtigungen oder Sperren des Netzwerkzugriffs musst du in der App-Verwaltung selbst auslösen.

<p align="center"><img src="../images/how-it-works.en.png" alt="Apps erzeugen Android-Systemsignale. Mingji liest sie als Shell-Benutzer, ordnet die Einträge und speichert sie auf dem Gerät. Die optionale Domainerfassung empfängt DNS-Anfragen über ein lokales VPN." width="900" /></p>

| Signalquelle | Was Mingji erkennen kann |
| --- | --- |
| Protokolle zu Berechtigungszugriffen (AppOps) | Welche App wann eine Berechtigung genutzt hat, einschließlich des von Android gespeicherten Verlaufs. |
| Verbindungstabellen | Mit welchen Adressen sich Apps verbunden haben. Standardmäßig werden die Tabellen alle fünf Sekunden abgetastet. |
| System-Traces (Perfetto) | Erkennbare Aufrufe von Systemdiensten und Datenverkehr pro Verbindung, sofern das System dies unterstützt. |
| Ereignisprotokolle | Wann ein Prozess gestartet wurde und welchen Grund Android dafür erfasst hat. |

### Vier Verbindungsarten

| Methode | Geeignet für | Ersteinrichtung | Nach einem Neustart |
| --- | --- | --- | --- |
| **Drahtloses Debugging** (empfohlen) | Die meisten Smartphones, ohne Root und Computer | Mit WLAN verbinden und einmal einen Kopplungscode eingeben | Die Kopplung bleibt. WLAN und drahtloses Debugging müssen an sein |
| **Netzwerk-Debugging** | Smartphones mit bereits offenem ADB-Port | Port suchen oder eingeben und bei Bedarf in Android bestätigen. Ohne Kopplungscode | Das Smartphone muss den Port erneut öffnen |
| **Shizuku** | Wer Shizuku bereits nutzt | Shizuku starten und Mingji erlauben | Shizuku muss laufen |
| **Root** | Gerootete Smartphones | Mingji im Root-Manager erlauben | Funktioniert, solange die Freigabe besteht |

Alle vier führen den Monitor als Shell-Benutzer aus. Nur mit Root oder mit als Root gestartetem Shizuku laufen die oben genannten Verwaltungsaktionen als Root.

> **Sicherheit beim Netzwerk-Debugging:** Mingji verbindet sich nur mit der lokalen Adresse des Smartphones und öffnet nie einen Port für dich. Ein mit `adb tcpip` oder ähnlich geöffneter Port ist meist auch für andere Geräte im selben Netzwerk erreichbar. Nutze ihn nur in vertrauenswürdigen Netzwerken, bestätige keine unbekannten Debugging-Anfragen und schließe den Port, wenn du ihn nicht brauchst.

Die **optionale Domainerfassung** empfängt DNS-Anfragen über ein lokales VPN und leitet sie nur dann unverändert an die DNS-Server des aktuellen Netzwerks weiter, wenn Android unverschlüsseltes DNS zulässt. Der übrige Datenverkehr geht direkt ans Ziel. Die Domainerfassung belegt den VPN-Platz des Systems. Meldet Android aktives privates DNS (auch wenn der Automatikmodus es aktiviert hat) oder ist ein Anbieter konfiguriert (strenger Modus), entfernt Mingji sein DNS-VPN und überlässt die Auflösung Androids System-Resolver, statt auf Klartext-DNS herabzustufen; sobald das Netzwerk keine Verschlüsselung mehr verlangt, wird die Erfassung automatisch fortgesetzt. Verschlüsseltes DNS innerhalb einer App (etwa DoH) bleibt außerhalb der Erfassung. Solange sie aktiv ist, zeigt die Benachrichtigung den aktuellen Status und eine Schaltfläche zum Beenden. Nach einem Neustart des Smartphones oder einem Update von Mingji wird sie automatisch wieder eingerichtet, sofern das System Mingji beim Hochfahren starten lässt (bei manchen, etwa ColorOS, muss das unter „Autostart“ erlaubt werden); nicht, wenn die VPN-Berechtigung entzogen wurde oder eine andere App den VPN-Platz belegt.

## Herunterladen und Überwachung starten

1. Lade auf einem ARM64-Smartphone mit Android 11 oder neuer die APK von [GitHub Releases](https://github.com/libai4hao/Mingji/releases/latest) herunter und installiere sie.
2. Wähle beim ersten Öffnen von Mingji eine Startmethode. Für die empfohlene Methode, drahtloses Debugging, verbinde dich mit dem WLAN und folge der Einrichtung, um Benachrichtigungen zu erlauben und die Entwickleroptionen zu aktivieren. Gib in der Benachrichtigung von Mingji den sechsstelligen Kopplungscode ein, den Android anzeigt. Lässt sich die Benachrichtigung nicht nutzen, tippe in Schritt 3 auf “Can’t type in the notification?” und gib den Code stattdessen im geteilten Bildschirm, in einem kleinen Fenster oder über die Schnelleinstellungs-Kachel ein. Ist bereits ein ADB-Port offen, kannst du auch Netzwerk-Debugging wählen.
3. Tippe auf der Seite **Monitor** auf **Start monitoring**. Während der Überwachung erscheint eine dauerhafte Benachrichtigung. Du kannst die Überwachung über die Benachrichtigung oder in der App beenden.

<p align="center">
  <a href="../images/pairing-split.en.png"><img src="../images/pairing-split.en.png" width="196" alt="Weitere Kopplungswege: geteilter Bildschirm oder kleines Fenster" /></a>&nbsp;
  <a href="../images/pairing-tile.en.png"><img src="../images/pairing-tile.en.png" width="196" alt="Weitere Kopplungswege: Schnelleinstellungs-Kachel" /></a>
</p>

Nach einem Neustart, einem Mingji-Update oder einer Unterbrechung des Debugging-Dienstes versucht Mingji, dieselbe Sitzung fortzusetzen, sobald die gewählte Verbindung verfügbar ist, und erneut, wenn du zur App zurückkehrst. Wenn die Karte **Monitoring interrupted** anzeigt, stelle die Verbindung wieder her und tippe auf **Resume**. Die Zeit der Unterbrechung zählt nicht zur Überwachungsdauer.

Stoppt der Monitor beim Netzwerk-Debugging, probiert Mingji den zuletzt genutzten Port oder sucht erneut einen lokalen Port, um die Sitzung fortzusetzen. Die Karte meldet, wenn kein Port gefunden wird oder eine Freigabe nötig ist.

Wenn du drahtloses Debugging nutzt, solltest du zusätzlich USB-Debugging einschalten. Ohne USB-Debugging kann Android beim Verlust der WLAN-Verbindung den Debugging-Dienst abschalten und die Überwachung beenden. **Settings › Connection › Backup connection** ist standardmäßig aus und nur für Smartphones gedacht, deren System bereits einen auf das Gerät beschränkten ADB-Port bereitstellt. Mingji prüft und nutzt diesen Port und öffnet keinen neuen.

**Bei Problemen:** Wenn Pairing oder Verbindung beim drahtlosen Debugging fehlschlagen, tippe auf der Pairing-Seite auf „Copy pairing diagnostics“; exportierte Protokoll-ZIPs enthalten außerdem `diagnostics/pairing.log` und `diagnostics/monitor.txt` (ohne Überwachungsdaten). Wenn das System eine Verwaltungsaktion ablehnt, zeigt die Seite den zurückgegebenen Grund; die vollständige Anfrage und Ausgabe stehen unter Settings › App management › Management log und in `raw/user_actions.csv` eines Exports. Hänge diese Diagnosedaten einer Meldung bei und entferne vorher alles, was du nicht teilen möchtest.

## Datenschutz und Grenzen

- **Die Aufzeichnungen bleiben auf deinem Smartphone.** Mingji verwendet keine Benutzerkonten und lädt keine Überwachungsdaten hoch. Die App kann auf GitHub nach Updates suchen. Wenn du ein Update auswählst, lädt sie die APK herunter und prüft Dateigröße, SHA-256-Prüfsumme und Signatur. Die Updatesuche lässt sich abschalten.
- **Die Einträge beschreiben Aktivitäten und Verbindungen.** Mingji kann anzeigen, dass eine Berechtigung verwendet oder ein Zugriff abgelehnt wurde. Nachrichten, Passwörter und Inhalte des Netzwerkverkehrs kann die App nicht einsehen.
- **Was erfasst werden kann, hängt vom System ab.** Kurze Verbindungen können zwischen zwei Abfragen enden. Aktionen wie direkte Dateizugriffe liefern möglicherweise kein auswertbares Signal. Messwerte zum Datenverkehr pro Verbindung setzen Android 14 oder neuer und passende Systemunterstützung voraus. Mingji lässt einige nicht bestätigbare Aktivitäten weg, um Fehlmeldungen zu reduzieren.
- **Übersicht und Rangliste zählen unterschiedlich.** Die Übersicht wird durch die von Android je Zeitabschnitt gespeicherten Zähler ergänzt und kann daher auch Zeit vor Beginn der Überwachung enthalten. Die Rangliste zählt nur Mingjis Einzeleinträge. Dauert eine Sitzung länger als 30 Tage, zählen die Übersicht **Session** und die Benachrichtigungszusammenfassung nur die letzten 30 Tage, die noch aufbewahrt werden, also denselben Zeitraum wie **30 days**.
- **Aufzeichnungen werden 30 Tage lang behalten.** Ältere Überwachungsdaten werden mit dem rollierenden Zeitfenster gelöscht; was du an Apps geändert hast, bleibt erhalten. Exporte, Übersicht und Rangliste decken dieses Fenster ab.
- **Während der Überwachung steigt der Akkuverbrauch.** Wie viel, hängt von der App-Aktivität ab. Beende die Überwachung über die Benachrichtigung, wenn du sie nicht mehr brauchst.

## Aus dem Quellcode bauen

Du brauchst JDK 17 und das Android SDK.

```sh
cd code
./gradlew :app:assembleDebug
```

Überwachungskategorien, Regeln für Auffälligkeiten und geschützte Apps sind im [Regelverzeichnis](../../code/app/src/main/assets/rules/) konfiguriert. Den Aufbau des Codes und Hinweise zur Mitarbeit findest du in [CONTRIBUTING.md](../../CONTRIBUTING.md).

## Mitarbeit und Lizenz

Issues und Pull Requests sind willkommen. Bitte melde Sicherheitsprobleme vertraulich nach den Hinweisen in [SECURITY.md](../../SECURITY.md).

Mingji steht unter der [Apache License 2.0](../../LICENSE). Drittanbieterkomponenten und ihre Lizenzen stehen in [NOTICE](../../NOTICE). Verwende Mingji auf Geräten, die dir gehören oder die du mit Erlaubnis nutzen darfst.

## Verlauf der GitHub-Sterne

<a href="https://www.star-history.com/#libai4hao/Mingji&amp;Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=libai4hao/Mingji&amp;type=Date&amp;theme=dark" />
    <img alt="Verlauf der GitHub-Sterne von Mingji" src="https://api.star-history.com/svg?repos=libai4hao/Mingji&amp;type=Date" />
  </picture>
</a>

<div align="center">

**Wenn Mingji dir hilft, die Aktivitäten deiner Apps zu verstehen, gib dem Projekt auf GitHub einen ⭐.**

</div>
