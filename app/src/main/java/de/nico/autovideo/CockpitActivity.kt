package de.nico.autovideo

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothDevice
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Vollbild-Cockpit im Tuning-Stil. Läuft auf dem Handy und – als eigenes Symbol
 * "AutoVideo Cockpit" – auf dem Android-Auto-Bildschirm, auch während der Fahrt
 * (wie die Video-Ansicht, Ansatz von AA Browser).
 */
class CockpitActivity : ComponentActivity() {
    private lateinit var view: TunerView
    private val ui = Handler(Looper.getMainLooper())
    private val beeped = HashMap<String, Long>()

    private val btPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) autoConnect() else view.status = "Bluetooth-Berechtigung fehlt"
    }

    private val listener = object : Obd.Listener {
        override fun onData(d: Obd.Data) {
            runOnUiThread { if (!isFinishing) handle(d) }
        }

        override fun onStatus(s: String) {
            runOnUiThread { if (!isFinishing) view.status = s }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = TunerView(this)
        view.settings = CarMonitor.settings(this)
        view.onSprintTap = {
            CarMonitor.armSprint()
            view.sprintText = CarMonitor.sprintText(this)
        }
        view.onSettingsTap = { showSettings() }
        view.sprintText = CarMonitor.sprintText(this)
        setContentView(view)
        hideBars()
        // Auf dem Handy quer, auf dem Auto-Display bleibt die Ausrichtung unberührt
        if (!onCarDisplay()) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    private fun onCarDisplay(): Boolean = try {
        Build.VERSION.SDK_INT >= 30 && (display?.displayId ?: 0) != 0
    } catch (e: Exception) {
        false
    }

    private fun hideBars() {
        try {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val c = WindowInsetsControllerCompat(window, window.decorView)
            c.hide(WindowInsetsCompat.Type.systemBars())
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } catch (e: Exception) {
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    override fun onStart() {
        super.onStart()
        autoConnect()
    }

    override fun onStop() {
        Obd.disconnect()
        CarMonitor.endTrip(this)
        view.warnings = emptyList()
        super.onStop()
    }

    // ---------- Verbinden ----------

    private fun autoConnect() {
        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            btPerm.launch(Manifest.permission.BLUETOOTH_CONNECT)
            return
        }
        if (Obd.adapterOff()) {
            view.status = "Bluetooth am Handy einschalten"
            return
        }
        val dev = Obd.lastDevice(this)
        if (dev != null) {
            Obd.disconnect()
            Obd.connect(this, dev, listener)
        } else {
            pickAdapter()
        }
    }

    @SuppressLint("MissingPermission")
    private fun pickAdapter() {
        val devs: List<BluetoothDevice> = Obd.pairedDevices(this)
        if (devs.isEmpty()) {
            view.status = "Kein gekoppelter OBD-Adapter (zuerst in den Bluetooth-Einstellungen koppeln)"
            return
        }
        val names = devs.map { (it.name ?: "?") + "\n" + it.address }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("OBD2-Adapter wählen")
            .setItems(names) { _, i ->
                Obd.disconnect()
                Obd.connect(this, devs[i], listener)
            }
            .show()
    }

    // ---------- Daten ----------

    private fun handle(d: Obd.Data) {
        val w = CarMonitor.onData(this, d, view.settings)
        view.setData(d)
        view.warnings = w.map { it.second }
        view.sprintText = CarMonitor.sprintText(this)
        val now = SystemClock.elapsedRealtime()
        for ((key, _) in w) {
            val last = beeped[key] ?: 0L
            if (now - last > 15_000) {
                beeped[key] = now
                beep()
            }
        }
    }

    private fun beep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 90)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 500)
            ui.postDelayed({ tg.release() }, 900)
        } catch (e: Exception) {
        }
    }

    // ---------- Einstellungen ----------

    private fun showSettings() {
        val s = view.settings
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        val pad = (16 * resources.displayMetrics.density).toInt()
        box.setPadding(pad, pad / 2, pad, 0)

        fun field(label: String, value: Int): EditText {
            val t = TextView(this)
            t.text = label
            box.addView(t)
            val e = EditText(this)
            e.inputType = InputType.TYPE_CLASS_NUMBER
            e.setText(value.toString())
            box.addView(e)
            return e
        }

        val shift = field("Schaltdrehzahl (U/min)", s.shiftRpm)
        val cold = field("Max. Drehzahl im Kaltmodus (U/min)", s.coldMaxRpm)
        val coolant = field("Motor gilt als warm ab Kühlwasser (°C)", s.warmCoolant)
        val oil = field("… und ab Öltemperatur (°C, wenn verfügbar)", s.warmOil)

        AlertDialog.Builder(this)
            .setTitle("Cockpit-Einstellungen")
            .setView(box)
            .setPositiveButton("Speichern") { _, _ ->
                val n = CarMonitor.Settings(
                    (shift.text.toString().toIntOrNull() ?: s.shiftRpm).coerceIn(2000, 8000),
                    (cold.text.toString().toIntOrNull() ?: s.coldMaxRpm).coerceIn(1500, 6000),
                    (coolant.text.toString().toIntOrNull() ?: s.warmCoolant).coerceIn(30, 110),
                    (oil.text.toString().toIntOrNull() ?: s.warmOil).coerceIn(30, 130)
                )
                CarMonitor.saveSettings(this, n)
                view.settings = n
                Toast.makeText(this, "Gespeichert", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }
}
