package de.nico.autovideo

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import java.lang.ref.WeakReference

/**
 * Startet die Sicherung (Backup.kt) für die ganze App: beim Öffnen, beim Verlassen
 * und beim Zurückspielen nach einer Neuinstallation.
 */
class AutoVideoApp : Application() {
    private var current: WeakReference<Activity>? = null
    private var warned = false

    override fun onCreate() {
        super.onCreate()
        Backup.onRestored = {
            Toast.makeText(
                this,
                "✓ Sicherung zurückgespielt: Einstellungen, Favoriten, Playlists, Markierungen",
                Toast.LENGTH_LONG
            ).show()
            current?.get()?.recreate()
        }
        Backup.start(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) {
                current = WeakReference(a)
                // Die Kachel "Cockpit" öffnet das neue Vollbild-Cockpit statt der alten Ansicht
                if (a is MainActivity) {
                    a.findViewById<View>(R.id.tileCockpit)?.setOnClickListener {
                        a.startActivity(Intent(a, CockpitActivity::class.java))
                    }
                }
                Backup.start(this@AutoVideoApp) // greift, sobald "Zugriff auf alle Dateien" erlaubt ist
                if (!Storage.hasAccess(this@AutoVideoApp) && !warned) {
                    warned = true
                    Toast.makeText(
                        this@AutoVideoApp,
                        "Für die Sicherung bitte \"Zugriff auf alle Dateien\" erlauben (Hinzufügen → Ordner wählen)",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }

            override fun onActivityStopped(a: Activity) {
                Backup.saveAsync(this@AutoVideoApp)
            }

            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }
}
