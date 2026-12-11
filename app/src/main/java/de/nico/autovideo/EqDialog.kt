package de.nico.autovideo

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.widget.Button
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

/** Klang-Einstellungen: Presets, Regler, Lautstärke-Boost und "Klang für alle Apps". */
object EqDialog {

    private class Def(
        val label: String, val min: Int, val max: Int, val unit: String,
        val get: () -> Int, val set: (Int) -> Unit
    )

    fun show(a: Activity) {
        if (!AudioFx.isAvailable(a)) {
            Toast.makeText(a, "Klang-Effekte werden auf diesem Gerät nicht unterstützt.", Toast.LENGTH_LONG).show()
            return
        }
        val dp = a.resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()
        fun heading(text: String): TextView {
            val t = TextView(a)
            t.text = text
            t.textSize = 16f
            t.setPadding(0, d(14), 0, d(4))
            return t
        }

        val root = LinearLayout(a)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(d(16), d(8), d(16), d(8))

        // --- Klang für alle Apps ---
        root.addView(heading("Wo wirkt der Klang?"))
        val global = CheckBox(a)
        global.text = "Klang für alle Apps (Spotify, YouTube Music …)"
        global.isChecked = AudioFx.globalWanted(a)
        root.addView(global)

        val aaOnly = CheckBox(a)
        aaOnly.text = "Nur wenn Android Auto verbunden ist"
        aaOnly.isChecked = AudioFx.aaOnly(a)
        aaOnly.isEnabled = global.isChecked
        root.addView(aaOnly)

        val sys = CheckBox(a)
        sys.text = "Systemweit erzwingen (experimentell)"
        sys.isChecked = AudioFx.systemWide(a)
        sys.isEnabled = global.isChecked
        root.addView(sys)

        val hint = TextView(a)
        hint.text = "Wirkt in Apps, die ihren Ton für Equalizer freigeben – z. B. Spotify, " +
            "YouTube Music, Amazon Music. Die App danach einmal neu starten bzw. ein Lied neu abspielen. " +
            "Wirkt es in einer App nicht, „Systemweit erzwingen“ versuchen."
        hint.textSize = 12f
        hint.setTextColor(Color.GRAY)
        root.addView(hint)

        global.setOnCheckedChangeListener { _, on ->
            AudioFx.setGlobalWanted(a, on)
            aaOnly.isEnabled = on
            sys.isEnabled = on
            if (on) GlobalFxService.start(a) else GlobalFxService.stop(a)
        }
        aaOnly.setOnCheckedChangeListener { _, on ->
            AudioFx.setAaOnly(a, on)
            GlobalFxService.refresh()
        }
        sys.setOnCheckedChangeListener { _, on -> AudioFx.setSystemWide(a, on) }

        // --- Lautstärke ---
        val defs = listOf(
            Def("Lautstärke-Maximierer", 0, AudioFx.MAX_LEVELS, "", { AudioFx.maxLevel(a) }, { AudioFx.setMaxLevel(a, it) }),
            Def("Lautstärke-Boost", 0, AudioFx.BOOST_MAX, " dB", { AudioFx.boostDb(a) }, { AudioFx.setBoostDb(a, it) }),
            Def("Subwoofer", 0, 100, " %", { AudioFx.subPct(a) }, { AudioFx.setSubPct(a, it) }),
            Def("Tiefen", AudioFx.TONE_MIN, AudioFx.TONE_MAX, " dB", { AudioFx.bassDb(a) }, { AudioFx.setBassDb(a, it) }),
            Def("Mitten", AudioFx.TONE_MIN, AudioFx.TONE_MAX, " dB", { AudioFx.midDb(a) }, { AudioFx.setMidDb(a, it) }),
            Def("Höhen", AudioFx.TONE_MIN, AudioFx.TONE_MAX, " dB", { AudioFx.trebleDb(a) }, { AudioFx.setTrebleDb(a, it) }),
            Def("Bass-Boost", 0, 1000, "", { AudioFx.bassBoost(a) }, { AudioFx.setBassBoost(a, it) })
        )
        val labels = ArrayList<TextView>()
        val bars = ArrayList<SeekBar>()

        // --- Effekte an/aus + Presets ---
        root.addView(heading("Klang-Effekte"))
        val enable = CheckBox(a)
        enable.text = "Equalizer, Bass und Subwoofer an"
        enable.isChecked = AudioFx.enabled
        enable.setOnCheckedChangeListener { _, c -> AudioFx.setEnabled(a, c) }
        root.addView(enable)

        root.addView(heading("Presets"))
        val presetScroll = HorizontalScrollView(a)
        val presetRow = LinearLayout(a)
        presetRow.orientation = LinearLayout.HORIZONTAL
        for (p in AudioFx.presets) {
            val b = Button(a)
            b.text = p.label
            b.isAllCaps = false
            b.setOnClickListener {
                AudioFx.applyPreset(a, p.id)
                enable.isChecked = true
                for (i in defs.indices) {
                    val v = defs[i].get()
                    bars[i].progress = (v - defs[i].min).coerceIn(0, defs[i].max - defs[i].min)
                    labels[i].text = defs[i].label + ": " + v + defs[i].unit
                }
                Toast.makeText(a, "Preset „${p.label}“", Toast.LENGTH_SHORT).show()
            }
            presetRow.addView(b)
        }
        presetScroll.addView(presetRow)
        root.addView(presetScroll)

        root.addView(heading("Selbst einstellen"))
        val maxHint = TextView(a)
        maxHint.text = "Lautstärke-Maximierer: 0 = aus, 1 = mittel, 2 = stark, 3 = extrem. " +
            "Hebt leise Stellen an und begrenzt Spitzen – so wird Video-Ton im Auto so laut wie Musik."
        maxHint.textSize = 12f
        maxHint.setTextColor(Color.GRAY)
        root.addView(maxHint)
        for (def in defs) {
            val t = TextView(a)
            t.text = def.label + ": " + def.get() + def.unit
            root.addView(t)
            labels.add(t)
            val sb = SeekBar(a)
            sb.max = def.max - def.min
            sb.progress = (def.get() - def.min).coerceIn(0, def.max - def.min)
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    val value = def.min + p
                    t.text = def.label + ": " + value + def.unit
                    if (fromUser) {
                        def.set(value)
                        if (def.label != "Lautstärke-Boost" && def.label != "Lautstärke-Maximierer") enable.isChecked = true
                    }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
            root.addView(sb)
            bars.add(sb)
        }

        val scroll = ScrollView(a)
        scroll.addView(root)
        AlertDialog.Builder(a)
            .setTitle("Klang")
            .setView(scroll)
            .setPositiveButton("Fertig", null)
            .show()
    }
}
