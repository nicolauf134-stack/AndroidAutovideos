# AutoVideo

Videos vom Handy in Android Auto: Das Bild läuft nur im Stand, der Ton auch während der Fahrt.

## So funktioniert es
- **Am Handy:** Mit „Videos hinzufügen“ einzelne Videos auswählen oder mit „Ordner hinzufügen“ einen ganzen Ordner samt Unterordnern übernehmen. Tippen spielt ab der letzten Stelle ab, lange drücken entfernt das Video aus der Liste.
- **Im Auto gibt es zwei Einträge:**
  - **AutoVideo** (Medien-App): Liste und Ton, auch während der Fahrt, mit Lenkradtasten.
  - **AutoVideo Bild**: Das Video mit Bild. Oben gibt es Play/Pause, 30 Sekunden zurück/vor und „Videos“ (Liste mit Vorschaubildern und „Weiter bei …“). Wenn das Auto etwa 10 Sekunden steht, kommt das Bild. Fährt das Auto los, wird das Bild sofort schwarz und der Ton läuft weiter.
- Ob das Auto steht, erkennt die App am Tacho (über Android Auto) und am GPS des Handys. Gibt es kein Signal, bleibt das Bild aus.
- Die App merkt sich, wo du in jedem Video warst.

## Installieren
1. Unter **Actions** den letzten Lauf von „APK bauen“ öffnen, unten **AutoVideo-APK** herunterladen, die ZIP entpacken und `app-debug.apk` installieren.
2. Beim ersten Start Standort, Benachrichtigungen und gegebenenfalls „Fahrzeugdaten“ erlauben.
3. **Android Auto für selbst installierte Apps freischalten:**
   Einstellungen → Android Auto → ganz unten etwa 10-mal auf **Version** tippen → bestätigen → Menü (⋮) → **Entwicklereinstellungen** → **Unbekannte Quellen** einschalten.
4. In Android Auto unter „Launcher anpassen“ die beiden AutoVideo-Einträge einblenden, falls sie fehlen.

Hinweis: Den Bild-Teil kann Google mit einem Android-Auto-Update jederzeit blockieren. Der Ton-Teil (Medien-App) ist offiziell unterstützt.
