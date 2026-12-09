package de.nico.autovideo

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Wertet die OBD-Daten aus: Kaltmodus, Warnungen, 0–100-Messung und Fahrtenlog.
 */
object CarMonitor {
    data class Settings(
        val shiftRpm: Int,
        val coldMaxRpm: Int,
        val warmCoolant: Int,
        val warmOil: Int
    )

    enum class Sprint { OFF, ARMED, RUNNING, DONE }

    private class Trip(val start: Long) {
        var end = start
        var km = 0.0
        var maxSpeed = 0
        var maxRpm = 0
        var maxBoost = 0f
        var maxCoolant = 0
        var maxOil = 0
        var minVolt = 99f
        var sprintBest = 0L
        var coldRevs = 0
        var lastData = 0L
        var idleSince = 0L
        var coldRevActive = false
    }

    private val de = Locale.GERMANY
    private var trip: Trip? = null

    var sprint = Sprint.OFF
        private set
    var sprintMs = 0L
        private set
    private var sprintStart = 0L
    private var lastSpeed: Int? = null
    private var lastTime = 0L

    private fun prefs(c: Context) =
        c.applicationContext.getSharedPreferences("carmon", Context.MODE_PRIVATE)

    // ---------- Einstellungen ----------

    fun settings(c: Context): Settings {
        val p = prefs(c)
        return Settings(
            p.getInt("shift", 6200),
            p.getInt("coldMax", 3000),
            p.getInt("warmCoolant", 80),
            p.getInt("warmOil", 90)
        )
    }

    fun saveSettings(c: Context, s: Settings) {
        prefs(c).edit()
            .putInt("shift", s.shiftRpm)
            .putInt("coldMax", s.coldMaxRpm)
            .putInt("warmCoolant", s.warmCoolant)
            .putInt("warmOil", s.warmOil)
            .apply()
    }

    /** true = Motor kalt, false = warm, null = noch keine Temperatur bekannt. */
    fun isCold(d: Obd.Data, s: Settings): Boolean? {
        val cool = d.coolant
        val oil = d.oilTemp
        if (cool == null && oil == null) return null
        if (cool != null && cool < s.warmCoolant) return true
        if (oil != null && oil < s.warmOil) return true
        return false
    }

    // ---------- 0–100 ----------

    fun armSprint() {
        sprint = Sprint.ARMED
        sprintMs = 0L
    }

    fun bestSprint(c: Context): Long = prefs(c).getLong("best0100", 0L)

    fun sprintText(c: Context): String {
        val best = bestSprint(c)
        val bestTxt = if (best > 0) "Bestzeit " + secs(best) else "Tippen zum Starten"
        return when (sprint) {
            Sprint.OFF -> "0–100 km/h\n$bestTxt"
            Sprint.ARMED -> "0–100 km/h\nBereit: anhalten, dann los"
            Sprint.RUNNING -> "0–100 km/h\nläuft …"
            Sprint.DONE -> "0–100 km/h\n" + secs(sprintMs) + if (sprintMs == best) "  🏆" else ""
        }
    }

    private fun secs(ms: Long) = String.format(de, "%.2f s", ms / 1000f)

    // ---------- Auswertung ----------

    /** Verarbeitet neue Daten und gibt die aktiven Warnungen zurück (Schlüssel, Text). */
    fun onData(c: Context, d: Obd.Data, s: Settings): List<Pair<String, String>> {
        val now = if (d.time > 0) d.time else System.currentTimeMillis()
        val rpm = d.rpm ?: 0
        val engineOn = rpm > 300
        val cold = isCold(d, s)

        // Fahrt mitschreiben
        val t: Trip? = trip ?: if (engineOn) Trip(now).also { trip = it } else null
        if (t != null) {
            val dt = if (t.lastData > 0) now - t.lastData else 0L
            if (dt in 1..5_000) d.speed?.let { t.km += it * dt / 3_600_000.0 }
            t.lastData = now
            t.end = now
            d.speed?.let { if (it > t.maxSpeed) t.maxSpeed = it }
            if (rpm > t.maxRpm) t.maxRpm = rpm
            d.mapKpa?.let { val b = (it - 101) / 100f; if (b > t.maxBoost) t.maxBoost = b }
            d.coolant?.let { if (it > t.maxCoolant) t.maxCoolant = it }
            d.oilTemp?.let { if (it > t.maxOil) t.maxOil = it }
            if (engineOn) d.volt?.let { if (it < t.minVolt) t.minVolt = it }
            val overRev = cold == true && rpm > s.coldMaxRpm + 150
            if (overRev && !t.coldRevActive) t.coldRevs++
            t.coldRevActive = overRev
            if (engineOn) {
                t.idleSince = 0L
            } else if (t.idleSince == 0L) {
                t.idleSince = now
            } else if (now - t.idleSince > 90_000) {
                endTrip(c)
            }
        }

        // 0–100 messen
        val v = d.speed
        if (v != null) {
            when (sprint) {
                Sprint.ARMED -> if (v > 0 && lastSpeed == 0) {
                    sprintStart = if (lastTime > 0) (lastTime + now) / 2 else now
                    sprint = Sprint.RUNNING
                }
                Sprint.RUNNING -> {
                    if (v >= 100) {
                        val lv = lastSpeed ?: 0
                        val end = if (v > lv && lastTime > 0) {
                            lastTime + ((100 - lv).toDouble() / (v - lv) * (now - lastTime)).toLong()
                        } else now
                        sprintMs = end - sprintStart
                        sprint = Sprint.DONE
                        val best = bestSprint(c)
                        if (best == 0L || sprintMs < best) prefs(c).edit().putLong("best0100", sprintMs).apply()
                        trip?.let { if (it.sprintBest == 0L || sprintMs < it.sprintBest) it.sprintBest = sprintMs }
                    } else if (v == 0 || now - sprintStart > 30_000) {
                        sprint = Sprint.ARMED
                    }
                }
                else -> {}
            }
            lastSpeed = v
            lastTime = now
        }

        // Warnungen
        val w = ArrayList<Pair<String, String>>()
        d.coolant?.let { if (it >= 112) w.add("hot" to "🔥 Kühlwasser $it °C – Motor zu heiß!") }
        d.oilTemp?.let { if (it >= 135) w.add("oil" to "🔥 Öl $it °C – zu heiß!") }
        d.volt?.let { u ->
            if (engineOn && u < 12.0f) {
                w.add("volt" to String.format(de, "🔋 Nur %.1f V bei laufendem Motor – Lichtmaschine/Batterie prüfen", u))
            } else if (!engineOn && u < 11.9f) {
                w.add("volt" to String.format(de, "🔋 Batterie schwach (%.1f V)", u))
            }
        }
        if (cold == true && rpm > s.coldMaxRpm + 150) {
            w.add("cold" to "❄ Motor noch kalt – unter ${s.coldMaxRpm} U/min bleiben!")
        }
        return w
    }

    // ---------- Fahrtenlog ----------

    /** Beendet die laufende Fahrt und speichert sie, wenn sie lang genug war. */
    fun endTrip(c: Context) {
        val t = trip ?: return
        trip = null
        if (t.end - t.start < 60_000 && t.km < 0.2) return
        val o = JSONObject()
            .put("start", t.start).put("end", t.end).put("km", t.km)
            .put("maxSpeed", t.maxSpeed).put("maxRpm", t.maxRpm)
            .put("maxBoost", t.maxBoost.toDouble()).put("maxCoolant", t.maxCoolant)
            .put("maxOil", t.maxOil).put("minVolt", if (t.minVolt < 99f) t.minVolt.toDouble() else 0.0)
            .put("sprint", t.sprintBest).put("coldRevs", t.coldRevs)
        val old = try {
            JSONArray(prefs(c).getString("trips", "[]"))
        } catch (e: Exception) {
            JSONArray()
        }
        val arr = JSONArray().put(o)
        for (i in 0 until minOf(old.length(), 49)) arr.put(old.opt(i))
        prefs(c).edit().putString("trips", arr.toString()).apply()
    }

    fun clearTrips(c: Context) {
        prefs(c).edit().remove("trips").apply()
    }

    /** Lesbare Zeilen für die gespeicherten Fahrten, neueste zuerst. */
    fun tripLines(c: Context): List<String> {
        val arr = try {
            JSONArray(prefs(c).getString("trips", "[]"))
        } catch (e: Exception) {
            JSONArray()
        }
        val df = SimpleDateFormat("dd.MM. HH:mm", de)
        val out = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val start = o.optLong("start")
            val min = (o.optLong("end") - start) / 60_000
            val km = o.optDouble("km")
            val avg = if (min > 0) (km / (min / 60.0)).toInt() else 0
            val sb = StringBuilder()
            sb.append("🚗 ").append(df.format(Date(start)))
                .append(" · ").append(min).append(" min · ")
                .append(String.format(de, "%.1f km", km)).append('\n')
            sb.append("Ø ").append(avg).append(" km/h · max ").append(o.optInt("maxSpeed")).append(" km/h · max ")
                .append(o.optInt("maxRpm")).append(" U/min\n")
            sb.append(String.format(de, "Ladedruck max %.2f bar", o.optDouble("maxBoost")))
                .append(" · Kühlwasser max ").append(o.optInt("maxCoolant")).append(" °C")
            if (o.optInt("maxOil") > 0) sb.append(" · Öl max ").append(o.optInt("maxOil")).append(" °C")
            val mv = o.optDouble("minVolt")
            if (mv > 0) sb.append(String.format(de, " · min %.1f V", mv))
            val sp = o.optLong("sprint")
            if (sp > 0) sb.append("\n0–100: ").append(secs(sp))
            val cr = o.optInt("coldRevs")
            if (cr > 0) sb.append("\n❄ ").append(cr).append("× kalt zu hoch gedreht")
            out.add(sb.toString())
        }
        return out
    }
}
