package de.nico.autovideo

import android.content.Context
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer

/**
 * Klang-Effekte für den Ton aus AutoVideo (Equalizer, Bass-Boost, Lautheit).
 * Wirkt nur auf das, was die App abspielt, nicht auf das Auto-System.
 *
 * Steuerung über einfache Tonregler: Subwoofer, Tiefen, Mitten, Höhen, Bass-Boost.
 */
object AudioFx {
    data class Preset(
        val id: String,
        val label: String,
        val bassDb: Int,
        val midDb: Int,
        val trebleDb: Int,
        val subPct: Int,
        val bassBoost: Int,
        val loudnessMb: Int
    )

    val presets = listOf(
        Preset("flat", "Normal", 0, 0, 0, 0, 0, 0),
        Preset("bass", "Bass", 7, 0, 2, 30, 700, 0),
        Preset("sub", "Subwoofer", 9, -1, 1, 80, 900, 0),
        Preset("submax", "Subwoofer Max", 10, -2, 1, 100, 1000, 0),
        Preset("pop", "Pop", 4, -1, 4, 20, 400, 0),
        Preset("rock", "Rock", 6, -2, 4, 25, 500, 0),
        Preset("treble", "Höhen klar", 1, 0, 7, 0, 100, 0),
        Preset("vocal", "Stimme", -4, 4, 2, 0, 0, 300),
        Preset("vshape", "Bass + Höhen", 7, -4, 7, 40, 600, 0),
        Preset("night", "Nacht", 3, 2, 3, 10, 300, 900)
    )

    const val TONE_MIN = -10
    const val TONE_MAX = 10
    private const val SUB_EXTRA_DB = 8f // zusätzliche Verstärkung des tiefsten Bandes bei 100 %

    private var eq: Equalizer? = null
    private var bass: BassBoost? = null
    private var loud: LoudnessEnhancer? = null
    private var appContext: Context? = null
    private var available = false

    private fun prefs(c: Context) =
        c.applicationContext.getSharedPreferences("audiofx", Context.MODE_PRIVATE)

    fun init(context: Context, sessionId: Int) {
        appContext = context.applicationContext
        try {
            eq = Equalizer(1000, sessionId)
            try { bass = BassBoost(1000, sessionId) } catch (e: Exception) {}
            try { loud = LoudnessEnhancer(sessionId) } catch (e: Exception) {}
            available = true
        } catch (e: Exception) {
            available = false
            return
        }
        apply(prefs(context).getBoolean("enabled", false))
    }

    fun isAvailable(context: Context): Boolean = available && eq != null

    val enabled: Boolean
        get() = appContext?.let { prefs(it).getBoolean("enabled", false) } ?: false

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("enabled", on).apply()
        apply(on)
    }

    fun bassDb(c: Context) = prefs(c).getInt("bassDb", 0)
    fun midDb(c: Context) = prefs(c).getInt("midDb", 0)
    fun trebleDb(c: Context) = prefs(c).getInt("trebleDb", 0)
    fun subPct(c: Context) = prefs(c).getInt("subPct", 0)
    fun bassBoost(c: Context) = prefs(c).getInt("bassBoost", 0)

    fun setBassDb(c: Context, v: Int) { save(c, "bassDb", v.coerceIn(TONE_MIN, TONE_MAX)); apply(true) }
    fun setMidDb(c: Context, v: Int) { save(c, "midDb", v.coerceIn(TONE_MIN, TONE_MAX)); apply(true) }
    fun setTrebleDb(c: Context, v: Int) { save(c, "trebleDb", v.coerceIn(TONE_MIN, TONE_MAX)); apply(true) }
    fun setSubPct(c: Context, v: Int) { save(c, "subPct", v.coerceIn(0, 100)); apply(true) }
    fun setBassBoost(c: Context, v: Int) { save(c, "bassBoost", v.coerceIn(0, 1000)); apply(true) }

    private fun save(c: Context, key: String, v: Int) {
        prefs(c).edit().putInt(key, v).putBoolean("enabled", true).apply()
    }

    fun applyPreset(context: Context, id: String) {
        val p = presets.firstOrNull { it.id == id } ?: return
        prefs(context).edit()
            .putBoolean("enabled", true)
            .putInt("bassDb", p.bassDb)
            .putInt("midDb", p.midDb)
            .putInt("trebleDb", p.trebleDb)
            .putInt("subPct", p.subPct)
            .putInt("bassBoost", p.bassBoost)
            .putInt("loud", p.loudnessMb)
            .apply()
        apply(true)
    }

    private fun apply(on: Boolean) {
        val c = appContext ?: return
        val e = eq ?: return
        try {
            e.enabled = on
            bass?.enabled = on
            loud?.enabled = on
            if (!on) return
            val p = prefs(c)
            val bassDb = p.getInt("bassDb", 0)
            val midDb = p.getInt("midDb", 0)
            val trebleDb = p.getInt("trebleDb", 0)
            val subPct = p.getInt("subPct", 0)
            val bb = maxOf(p.getInt("bassBoost", 0), subPct * 10)
            val loudMb = p.getInt("loud", 0)

            val range = e.bandLevelRange
            val min = range[0].toInt()
            val max = range[1].toInt()
            val n = e.numberOfBands.toInt()

            // tiefstes Band für den Subwoofer-Zuschlag finden
            var lowest = 0
            var lowestHz = Int.MAX_VALUE
            for (b in 0 until n) {
                val hz = e.getCenterFreq(b.toShort()) / 1000
                if (hz < lowestHz) { lowestHz = hz; lowest = b }
            }
            for (b in 0 until n) {
                val hz = e.getCenterFreq(b.toShort()) / 1000
                var g = when {
                    hz < 250 -> bassDb.toFloat()
                    hz < 4000 -> midDb.toFloat()
                    else -> trebleDb.toFloat()
                }
                if (b == lowest) g += subPct / 100f * SUB_EXTRA_DB
                val mb = (g * 100).toInt().coerceIn(min, max)
                e.setBandLevel(b.toShort(), mb.toShort())
            }
            bass?.setStrength(bb.coerceIn(0, 1000).toShort())
            loud?.setTargetGain(loudMb)
        } catch (ex: Exception) {}
    }
}
