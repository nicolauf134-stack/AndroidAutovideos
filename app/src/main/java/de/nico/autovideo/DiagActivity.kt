package de.nico.autovideo

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothDevice
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Mini-VCDS: Steuergeräte suchen, Fehlerspeicher lesen/löschen, Teilenummern und
 * Kennungen lesen. Eigenes Symbol "AutoVideo Diagnose". Codieren kommt später.
 */
class DiagActivity : ComponentActivity() {
    private val exec = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var modulesBox: LinearLayout
    private lateinit var actionBox: LinearLayout
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private val modules = ArrayList<Uds.Module>()
    private val report = StringBuilder()
    private val copper = Color.parseColor("#D98B4A")

    private val btPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) pickAdapter() else toast("Ohne Bluetooth-Berechtigung geht es nicht.")
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun btn(label: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.isAllCaps = false
        b.setTextColor(Color.WHITE)
        b.setBackgroundColor(Color.parseColor("#2A221C"))
        b.setPadding(dp(12), dp(10), dp(12), dp(10))
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(6)
        b.layoutParams = lp
        b.setOnClickListener { onClick() }
        return b
    }

    private fun label(text: String, size: Float, color: Int = Color.WHITE): TextView {
        val t = TextView(this)
        t.text = text
        t.textSize = size
        t.setTextColor(color)
        return t
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Obd.disconnect() // der Cockpit-Adapter darf nicht gleichzeitig laufen

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(28), dp(16), dp(16))

        root.addView(label("AutoVideo Diagnose", 24f, copper))
        status = label("Nicht verbunden", 14f, Color.LTGRAY)
        status.setPadding(0, dp(4), 0, dp(8))
        root.addView(status)
        root.addView(label("Zündung AN, Motor aus oder an. Es wird nichts verändert, außer du löschst Fehler.", 12f, Color.GRAY))

        root.addView(btn("🔌  Adapter verbinden") { pickAdapter() })
        root.addView(btn("🔍  Steuergeräte suchen") { scan() })

        val h = label("Steuergeräte", 16f, copper)
        h.setPadding(0, dp(14), 0, 0)
        root.addView(h)
        modulesBox = LinearLayout(this)
        modulesBox.orientation = LinearLayout.VERTICAL
        root.addView(modulesBox)

        actionBox = LinearLayout(this)
        actionBox.orientation = LinearLayout.VERTICAL
        actionBox.visibility = View.GONE
        root.addView(actionBox)

        val h2 = label("Ergebnis", 16f, copper)
        h2.setPadding(0, dp(14), 0, dp(4))
        root.addView(h2)
        logView = label("", 13f, Color.WHITE)
        logView.typeface = Typeface.MONOSPACE
        logView.setTextIsSelectable(true)
        root.addView(logView)
        root.addView(btn("📄  Bericht speichern") { saveReport() })

        logScroll = ScrollView(this)
        logScroll.setBackgroundColor(Color.parseColor("#14110F"))
        logScroll.addView(root)
        setContentView(logScroll)
    }

    override fun onDestroy() {
        super.onDestroy()
        exec.execute { Uds.close() }
    }

    private fun setStatus(s: String) {
        status.text = s
    }

    private fun log(s: String) {
        report.append(s).append('\n')
        runOnUiThread {
            logView.append(s + "\n")
            logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    // ---------- Verbinden ----------

    @SuppressLint("MissingPermission")
    private fun pickAdapter() {
        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            btPerm.launch(Manifest.permission.BLUETOOTH_CONNECT)
            return
        }
        if (Obd.adapterOff()) {
            toast("Bluetooth ist aus.")
            return
        }
        val devs = Obd.pairedDevices(this)
        if (devs.isEmpty()) {
            toast("Kein gekoppeltes Gerät. Den ELM327 zuerst in den Bluetooth-Einstellungen koppeln (PIN 1234 oder 0000).")
            return
        }
        val names = devs.map { (it.name ?: "?") + "\n" + it.address }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Adapter wählen")
            .setItems(names) { _, i -> connect(devs[i]) }
            .show()
    }

    private fun connect(dev: BluetoothDevice) {
        getSharedPreferences("obd", MODE_PRIVATE).edit().putString("last", dev.address).apply()
        setStatus("Verbinde …")
        exec.execute {
            val err = Uds.connect(dev)
            runOnUiThread {
                if (err == null) {
                    setStatus("✓ Verbunden: " + Uds.adapter)
                    log("Adapter: " + Uds.adapter)
                } else {
                    setStatus("✗ $err")
                }
            }
        }
    }

    // ---------- Suchen ----------

    private fun scan() {
        if (!Uds.connected) {
            toast("Erst den Adapter verbinden.")
            return
        }
        modules.clear()
        modulesBox.removeAllViews()
        actionBox.visibility = View.GONE
        log("— Suche Steuergeräte —")
        exec.execute {
            try {
                val found = Uds.scan { s -> runOnUiThread { setStatus(s) } }
                runOnUiThread {
                    modules.addAll(found)
                    showModules()
                    setStatus(
                        if (found.isEmpty()) "Keine Steuergeräte gefunden. Zündung an? Adapter richtig gesteckt?"
                        else "${found.size} Steuergeräte gefunden"
                    )
                    for (m in found) log("• ${m.name}  (0x%03X)  ${m.info}".format(m.req))
                }
            } catch (e: Exception) {
                runOnUiThread { setStatus("✗ Verbindung verloren: ${e.message}") }
            }
        }
    }

    private fun showModules() {
        modulesBox.removeAllViews()
        for (m in modules) {
            val extra = if (m.info.isNotEmpty()) "\n" + m.info else ""
            modulesBox.addView(btn("${m.name}  (0x%03X)$extra".format(m.req)) { selectModule(m) })
        }
    }

    private fun selectModule(m: Uds.Module) {
        actionBox.removeAllViews()
        actionBox.visibility = View.VISIBLE
        val t = label("▶ ${m.name}", 16f, Color.WHITE)
        t.setPadding(0, dp(12), 0, 0)
        actionBox.addView(t)
        actionBox.addView(btn("⚠  Fehlerspeicher lesen") { readDtc(m) })
        actionBox.addView(btn("🏷  Teilenummern & Versionen") { readIds(m) })
        actionBox.addView(btn("🔎  Eigene Kennung (DID) lesen") { askDid(m) })
        actionBox.addView(btn("🧹  Fehlerspeicher löschen") { confirmClear(m) })
    }

    // ---------- Aktionen ----------

    private fun task(m: Uds.Module, title: String, work: () -> Unit) {
        if (!Uds.connected) {
            toast("Nicht verbunden.")
            return
        }
        log("")
        log("— $title: ${m.name} —")
        exec.execute {
            try {
                work()
            } catch (e: Exception) {
                log("✗ Verbindung verloren: ${e.message}")
                runOnUiThread { setStatus("✗ Verbindung verloren") }
            }
        }
    }

    private fun readDtc(m: Uds.Module) = task(m, "Fehlerspeicher") {
        val r = Uds.request(m.req, m.resp, 0x19, 0x02, 0xFF)
        val d = r.data
        if (d == null) {
            log("Keine Fehlerliste: " + Uds.nrcText(r.nrc))
        } else {
            val list = Uds.decodeDtcs(d)
            if (list.isEmpty()) log("✓ Keine Fehler gespeichert") else {
                log("${list.size} Fehler:")
                list.forEach { log("  $it") }
            }
        }
    }

    private fun readIds(m: Uds.Module) = task(m, "Kennungen") {
        var any = false
        for ((did, name) in Uds.DIDS) {
            val v = Uds.readDid(m, did)
            if (v != null) {
                any = true
                log("%-22s %s".format(name, v))
            }
        }
        if (!any) log("Keine Kennungen lesbar")
    }

    private fun askDid(m: Uds.Module) {
        val e = EditText(this)
        e.inputType = InputType.TYPE_CLASS_TEXT
        e.hint = "z. B. F187"
        AlertDialog.Builder(this)
            .setTitle("Kennung (DID, 4 Hex-Zeichen)")
            .setView(e)
            .setPositiveButton("Lesen") { _, _ ->
                val did = e.text.toString().trim().toIntOrNull(16)
                if (did == null || did !in 0..0xFFFF) {
                    toast("Bitte 4 Hex-Zeichen, z. B. F187")
                } else {
                    task(m, "DID %04X".format(did)) {
                        val r = Uds.request(m.req, m.resp, 0x22, did shr 8, did and 0xFF)
                        val d = r.data
                        if (d == null || d.size < 4) log("Keine Antwort: " + Uds.nrcText(r.nrc))
                        else {
                            val v = d.copyOfRange(3, d.size)
                            log("Text: " + Uds.formatValue(v))
                            log("Hex:  " + v.joinToString(" ") { "%02X".format(it) })
                        }
                    }
                }
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    private fun confirmClear(m: Uds.Module) {
        AlertDialog.Builder(this)
            .setTitle("Fehlerspeicher löschen?")
            .setMessage(
                "Löscht alle gespeicherten Fehler von „${m.name}“. Bestehende Fehler kommen wieder. " +
                    "Lies vorher den Fehlerspeicher und speichere den Bericht, damit du die Fehler noch hast."
            )
            .setPositiveButton("Löschen") { _, _ ->
                task(m, "Fehlerspeicher löschen") {
                    val r = Uds.request(m.req, m.resp, 0x14, 0xFF, 0xFF, 0xFF)
                    if (r.ok) log("✓ Gelöscht") else log("Nicht gelöscht: " + Uds.nrcText(r.nrc))
                }
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    // ---------- Bericht ----------

    private fun saveReport() {
        if (report.isEmpty()) {
            toast("Noch nichts zu speichern.")
            return
        }
        val name = "diag_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.GERMANY).format(Date()) + ".txt"
        try {
            val dir = if (Storage.hasAccess(this)) File(Backup.dir(), "Diagnose")
            else File(getExternalFilesDir(null), "Diagnose")
            dir.mkdirs()
            val f = File(dir, name)
            f.writeText(report.toString())
            toast("Gespeichert: ${f.absolutePath}")
        } catch (e: Exception) {
            toast("Speichern fehlgeschlagen: ${e.message}")
        }
    }
}
