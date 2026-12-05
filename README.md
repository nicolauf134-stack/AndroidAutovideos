# AutoVideo

Videos vom Handy auf dem Bildschirm im Auto (Android Auto) – aufgebaut wie **AA Browser**: Die App selbst läuft direkt auf dem Auto-Display.

## Voraussetzungen
- Handy mit **Android 15 oder neuer** (wie bei AA Browser).
- In Android Auto: Entwicklereinstellungen → **Unbekannte Quellen** an.

## So funktioniert es
- **Am Handy oder im Auto:** Mit „+ Videos“ einzelne Videos oder mit „+ Ordner“ einen ganzen Ordner (mit Unterordnern) hinzufügen. Am besten am Handy machen, die Dateiauswahl ist dort einfacher.
- **Im Auto:** „AutoVideo“ öffnen → Video antippen → Vollbild-Player mit Play/Pause, Vor/Zurück und Zeitleiste. „← Liste“ führt zurück.
- **Während der Fahrt** (per GPS erkannt) wird das Bild schwarz abgedeckt, der Ton läuft weiter. Steht das Auto etwa 5 Sekunden, kommt das Bild zurück.
- Lange drücken auf ein Video entfernt es aus der Liste (die Datei bleibt auf dem Handy).
- Die App merkt sich, wo du in jedem Video warst.

## Installieren
1. Unter **Actions** den letzten Lauf von „APK bauen“ öffnen, unten **AutoVideo-APK** herunterladen, die ZIP entpacken und `app-debug.apk` installieren.
2. Die App einmal am Handy öffnen und **Standort** sowie Benachrichtigungen erlauben.
3. **Android Auto für selbst installierte Apps freischalten:**
   Einstellungen → Android Auto → ganz unten etwa 10-mal auf **Version** tippen → bestätigen → Menü (⋮) → **Entwicklereinstellungen** → **Unbekannte Quellen** einschalten.
4. Android Auto einmal beenden (Einstellungen → Apps → Android Auto → Beenden erzwingen) und das Handy neu verbinden.

## Wenn die App im Auto nicht startet
Wie bei AA Browser: Erst eine andere Navi-App (z. B. **Waze**) öffnen, dann AutoVideo.
