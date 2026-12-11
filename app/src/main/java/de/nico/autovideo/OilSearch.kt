package de.nico.autovideo

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import java.util.concurrent.Executors

/** Umrechnungen, mit denen ein Rohwert zur Temperatur in °C wird. */
object OilFormulas {
    val NAMES = listOf(
        "1 Byte: Wert − 40",
        "1 Byte: Wert × 0,75 − 48",
        "2 Byte: Wert / 10",
        "2 Byte: Wert / 100",
        "2 Byte: Wert / 10 − 273,15",
        "2 Byte: Wert / 10 − 40",
        "1 Byte: Wert / 2 − 40"
    )

    fun sizeOf(f: Int) = if (f == 0 || f == 1 || f == 6) 1 else 2

    fun apply(f: Int, b: IntArray): Double? {
        if (b.size < sizeOf(f)) return null
        val v1 = b[0].toDouble()
        val v2 = if (b.size >= 2) (b[0] * 256 + b[1]).toDouble() else 0.0
        return when (f) {
            0 -> v1 - 40
            1 -> v1 * 0.75 - 48
            2 -> v2 / 10
            3 -> v2 / 100
            4 -> v2 / 10 - 273.15
            5 -> v2 / 10 - 40
            6 -> v1 / 2 - 40
            else -> null
        }
    }
}

/**
 * Sucht den Wert der Motoröltemperatur im Motorsteuergerät: Zweimal alle Kennungen
 * (DIDs) lesen, einmal bei kaltem und einmal bei warmem Motor, und die Werte finden,
 * die dabei von „kalt" auf „heiß" steigen.
 */
class OilSearchActivity : ComponentActivity() {
    private val exec = Executors.newSingleThreadExecutor()
    private lateinit var info: TextView
    private lateinit var results: TextView
    private lateinit var bar: TextView
    private lateinit var coldBtn: Button
    private lateinit var warmBtn: Button
    private lateinit var stopBtn: Button
    @Volatile private var stop = false
    @Volatile private var busy = false

    private val ENG_REQ = 0x7E0
    private val ENG_RESP = 0x7E8

    private val RANGES = listOf(
        "F400–F4FF  (Standard-OBD-Spiegel)" to (0xF400..0xF4FF),
        "2000–20FF" to (0x2000..0x20FF),
        "2100–21FF" to (0x2100..0x21FF),
        "2200–22FF" to (0x2200..0x22FF),
        "1000–10FF" to (0x1000..0x10FF),
        "0100–01FF" to (0x0100..0x01FF)
    )
    private var chosen = booleanArrayOf(true, true, true, false, false, false)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val prefs get() = getSharedPreferences("oilsearch", MODE_PRIVATE)

    private fun btn(label: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.isAllCaps = false
        b.setTextColor(Color.WHITE)
        b.setBackgroundColor(Color.parseColor("#2A221C"))
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.topMargin = dp(8)
        b.layoutParams = lp
        b.setOnClickListener { onClick() }
        return b
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.parseColor("#14100C"))
        root.setPadding(dp(14), dp(40), dp(14), dp(14))

        val title = TextView(this)
        title.text = "Öltemperatur suchen"
        title.textSize = 22f
        title.setTextColor(Color.parseColor("#FF8A2B"))
        title.typeface = Typeface.DEFAULT_BOLD
        root.addView(title)

        info = TextView(this)
        info.setTextColor(Color.LTGRAY)
        info.textSize = 14f
        info.text = "So geht's: 1) Messung bei KALTEM Motor (vor dem Losfahren, Zündung an). " +
            "2) Eine Strecke fahren, bis der Motor warm ist (Öl ≈ 90 °C). 3) Im Stand mit Zündung an " +
            "die WARM-Messung starten. Die App zeigt dann Werte, die dabei von kalt auf heiß gestiegen sind. " +
            "Dauert je Messung ein paar Minuten. Bluetooth-Verbindung darf zwischen den Messungen getrennt sein."
        root.addView(info)

        coldBtn = btn("1) Kalt-Messung starten") { startSnapshot("cold") }
        warmBtn = btn("2) Warm-Messung starten und auswerten") { startSnapshot("warm") }
        root.addView(coldBtn)
        root.addView(warmBtn)
        root.addView(btn("Suchbereiche wählen") { chooseRanges() })
        stopBtn = btn("Abbrechen") { stop = true }
        stopBtn.visibility = View.GONE
        root.addView(stopBtn)
        root.addView(btn("Gefundene Werte neu auswerten") { evaluate() })
        root.addView(btn("Fertigen Wert löschen (zurück auf Standard)") {
            getSharedPreferences("obd", MODE_PRIVATE).edit().remove("oilDid").remove("oilF").apply()
            Toast.makeText(this, "Gelöscht", Toast.LENGTH_SHORT).show()
        })

        bar = TextView(this)
        bar.setTextColor(Color.WHITE)
        bar.setPadding(0, dp(10), 0, dp(4))
        root.addView(bar)

        results = TextView(this)
        results.setTextColor(Color.WHITE)
        results.textSize = 13f
        results.typeface = Typeface.MONOSPACE
        val sv = ScrollView(this)
        sv.addView(results)
        root.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        refreshState()
    }

    override fun onDestroy() {
        stop = true
        super.onDestroy()
    }

    private fun refreshState() {
        val c = prefs.getString("cold", null)
        val w = prefs.getString("warm", null)
        bar.text = "Kalt-Messung: " + (if (c != null) "${c.split(";").size} Werte gespeichert" else "fehlt") +
            "\nWarm-Messung: " + (if (w != null) "${w.split(";").size} Werte gespeichert" else "fehlt")
    }

    private fun chooseRanges() {
        val tmp = chosen.copyOf()
        AlertDialog.Builder(this)
            .setTitle("Welche Bereiche durchsuchen?")
            .setMultiChoiceItems(RANGES.map { it.first }.toTypedArray(), tmp) { _, i, on -> tmp[i] = on }
            .setPositiveButton("OK") { _, _ -> chosen = tmp }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    // ---------- Messung ----------

    private fun startSnapshot(which: String) {
        if (busy) return
        busy = true
        stop = false
        coldBtn.isEnabled = false
        warmBtn.isEnabled = false
        stopBtn.visibility = View.VISIBLE
        val ranges = RANGES.filterIndexed { i, _ -> chosen[i] }.map { it.second }
        exec.execute {
            try {
                Obd.disconnect()
                if (!Uds.connected) {
                    val dev = Obd.lastDevice(this)
                    if (dev == null) {
                        post("Kein OBD-Adapter bekannt. Erst in „AutoVideo Diagnose“ verbinden.")
                        return@execute
                    }
                    post("Verbinde …")
                    val err = Uds.connect(dev)
                    if (err != null) {
                        post("Keine Verbindung: $err")
                        return@execute
                    }
                }
                val m = Uds.Module("Motor", ENG_REQ, ENG_RESP)
                val total = ranges.sumOf { it.count() }
                var done = 0
                var found = 0
                val sb = StringBuilder()
                for (r in ranges) {
                    for (did in r) {
                        if (stop) break
                        val resp = Uds.request(m.req, m.resp, 0x22, did shr 8, did and 0xFF)
                        val d = resp.data
                        if (d != null && d.size in 4..7 && (d[0].toInt() and 0xFF) == 0x62) {
                            val v = d.copyOfRange(3, d.size)
                            if (sb.isNotEmpty()) sb.append(';')
                            sb.append("%04X".format(did)).append(':')
                                .append(v.joinToString("") { "%02X".format(it) })
                            found++
                        }
                        done++
                        if (done % 8 == 0) post("Messung $which: $done von $total geprüft, $found Werte gefunden")
                    }
                    if (stop) break
                }
                if (stop) {
                    post("Abgebrochen. Nichts gespeichert.")
                } else if (found == 0) {
                    post("Keine Werte gefunden. Zündung an? Motorsteuergerät antwortet auf 0x7E0 nicht auf diese Bereiche.")
                } else {
                    prefs.edit().putString(which, sb.toString()).apply()
                    post("Fertig: $found Werte gespeichert ($which).")
                    runOnUiThread { evaluate() }
                }
            } catch (e: Exception) {
                post("Fehler: ${e.message}")
            } finally {
                busy = false
                runOnUiThread {
                    coldBtn.isEnabled = true
                    warmBtn.isEnabled = true
                    stopBtn.visibility = View.GONE
                    refreshState()
                }
            }
        }
    }

    private fun post(s: String) = runOnUiThread { if (!isFinishing) results.text = s }

    // ---------- Auswertung ----------

    private class Hit(val did: Int, val f: Int, val cold: Double, val warm: Double)

    private fun parse(s: String?): Map<Int, IntArray> {
        if (s == null) return emptyMap()
        val m = HashMap<Int, IntArray>()
        for (e in s.split(";")) {
            val p = e.split(":")
            if (p.size != 2) continue
            val did = p[0].toIntOrNull(16) ?: continue
            val h = p[1]
            val b = IntArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16) }
            m[did] = b
        }
        return m
    }

    private fun evaluate() {
        val cold = parse(prefs.getString("cold", null))
        val warm = parse(prefs.getString("warm", null))
        if (cold.isEmpty() || warm.isEmpty()) {
            results.text = "Erst beide Messungen (kalt und warm) machen."
            return
        }
        val hits = ArrayList<Hit>()
        for ((did, cb) in cold) {
            val wb = warm[did] ?: continue
            for (f in OilFormulas.NAMES.indices) {
                if (cb.size != OilFormulas.sizeOf(f) || wb.size != cb.size) continue
                val c = OilFormulas.apply(f, cb) ?: continue
                val w = OilFormulas.apply(f, wb) ?: continue
                if (c in -25.0..55.0 && w in 55.0..140.0 && w - c >= 15.0) hits.add(Hit(did, f, c, w))
            }
        }
        // Werte, die wohl das Kühlwasser sind, stehen mit vorn; Öl liegt meist 5–25 °C darüber
        hits.sortBy { Math.abs(it.warm - 90.0) }
        val top = hits.take(14)
        if (top.isEmpty()) {
            results.text = "Kein Treffer. Mögliche Gründe: Der Motor war bei „kalt“ nicht wirklich kalt oder bei „warm“ " +
                "nicht richtig warm, oder der Wert liegt in einem nicht durchsuchten Bereich " +
                "(unter „Suchbereiche wählen“ weitere Bereiche anhaken und beide Messungen wiederholen)."
            return
        }
        results.text = "Treffer (tippe unten einen an, um ihn als Öltemperatur zu übernehmen).\n" +
            "Mehrere Treffer: Kühlwasser, Öl und Ansaugluft steigen alle. Öl zeigt kalt etwa Außentemperatur und warm etwa 85–110 °C.\n\n" +
            top.mapIndexed { i, h ->
                "${i + 1}) DID %04X  %.0f °C → %.0f °C\n    %s".format(h.did, h.cold, h.warm, OilFormulas.NAMES[h.f])
            }.joinToString("\n")
        val ctl = results.parent as? ScrollView
        ctl?.post { chooseHit(top) }
    }

    private fun chooseHit(top: List<Hit>) {
        val items = top.mapIndexed { i, h -> "${i + 1}) %04X: %.0f → %.0f °C".format(h.did, h.cold, h.warm) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Welcher Wert ist die Öltemperatur?")
            .setItems(items) { _, i -> confirmHit(top[i]) }
            .setNegativeButton("Später", null)
            .show()
    }

    private fun confirmHit(h: Hit) {
        AlertDialog.Builder(this)
            .setTitle("Übernehmen?")
            .setMessage("DID %04X (%s)\nkalt %.0f °C, warm %.0f °C\n\nDas Cockpit zeigt damit die Öltemperatur an. Ob der Wert stimmt, siehst du im Cockpit: Er sollte langsamer steigen als das Kühlwasser.".format(h.did, OilFormulas.NAMES[h.f], h.cold, h.warm))
            .setPositiveButton("Übernehmen") { _, _ ->
                getSharedPreferences("obd", MODE_PRIVATE).edit()
                    .putInt("oilDid", h.did).putInt("oilF", h.f).apply()
                Toast.makeText(this, "Übernommen. Cockpit neu öffnen.", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }
}
