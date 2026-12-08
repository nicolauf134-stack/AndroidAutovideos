package de.nico.autovideo

import android.content.Context
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer

/**
 * Klang-Effekte für den Ton aus AutoVideo (Equalizer, Bass-Boost, Lautheit).
 * Wirkt nur auf das, was die App abspielt, nicht auf das Auto-System.
 */
object AudioFx {
    data class Profile(
        val id: String,
        val label: String,
        val points: List<Pair<Int, Float>>, // Frequenz (Hz) -> Verstärkung (dB)
        val bass: Int,                       // 0..1000
        val loudnessMb: Int                  // Lautheit in Millibel
    )

    val profiles = listOf(
        Profile("flat", "Normal", listOf(60 to 0f, 230 to 0f, 910 to 0f, 3600 to 0f, 14000 to 0f), 0, 0),
        Profile("bass", "Bass", listOf(60 to 10f, 230 to 7f, 910 to 1f, 3600 to 0f, 14000 to 2f), 1000, 0),
        Profile("pop", "Pop", listOf(60 to 5f, 230 to 2f, 910 to -1f, 3600 to 3f, 14000 to 5f), 500, 0),
        Profile("rock", "Rock", listOf(60 to 6f, 230 to 3f, 910 to -2f, 3600 to 3f, 14000 to 4f), 500, 0),
        Profile("voice", "Stimme", listOf(60 to -5f, 230 to -2f, 910 to 4f, 3600 to 4f, 14000 to -1f), 0, 300),
        Profile("night", "Nacht", listOf(60 to 3f, 230 to 2f, 910 to 2f, 3600 to 2f, 14000 to 2f), 300, 900)
    )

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
        applySaved(prefs(context).getBoolean("enabled", false))
    }

    fun isAvailable(context: Context): Boolean = available && eq != null

    val enabled: Boolean
        get() = appContext?.let { prefs(it).getBoolean("enabled", false) } ?: false

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("enabled", on).apply()
        applySaved(on)
    }

    private fun applySaved(on: Boolean) {
        val c = appContext ?: return
        val p = prefs(c)
        try {
            eq?.enabled = on
            bass?.enabled = on
            loud?.enabled = on
            if (!on) return
            val prof = p.getString("profile", "flat") ?: "flat"
            if (prof == "custom") {
                val n = bandCount()
                val (min, max) = levelRange()
                for (b in 0 until n) {
                    val mb = p.getInt("band_$b", 0).coerceIn(min, max)
                    eq?.setBandLevel(b.toShort(), mb.toShort())
                }
                bass?.setStrength(p.getInt("bass", 0).toShort())
                loud?.setTargetGain(p.getInt("loud", 0))
            } else {
                applyProfileInternal(profiles.firstOrNull { it.id == prof } ?: profiles[0])
            }
        } catch (e: Exception) {}
    }

    fun applyProfile(context: Context, id: String) {
        val prof = profiles.firstOrNull { it.id == id } ?: return
        prefs(context).edit().putString("profile", id).putBoolean("enabled", true).apply()
        try {
            eq?.enabled = true
            bass?.enabled = true
            loud?.enabled = true
        } catch (e: Exception) {}
        applyProfileInternal(prof)
    }

    private fun applyProfileInternal(prof: Profile) {
        val e = eq ?: return
        try {
            val range = e.bandLevelRange
            val min = range[0].toInt()
            val max = range[1].toInt()
            val n = e.numberOfBands.toInt()
            for (b in 0 until n) {
                val hz = e.getCenterFreq(b.toShort()) / 1000
                val mb = (gainDbAt(prof.points, hz) * 100).toInt().coerceIn(min, max)
                e.setBandLevel(b.toShort(), mb.toShort())
            }
            bass?.setStrength(prof.bass.coerceIn(0, 1000).toShort())
            loud?.setTargetGain(prof.loudnessMb)
        } catch (ex: Exception) {}
    }

    fun bandCount(): Int = try { eq?.numberOfBands?.toInt() ?: 0 } catch (e: Exception) { 0 }

    fun bandFreqHz(b: Int): Int = try { eq!!.getCenterFreq(b.toShort()) / 1000 } catch (e: Exception) { 0 }

    fun levelRange(): Pair<Int, Int> = try {
        val r = eq!!.bandLevelRange
        r[0].toInt() to r[1].toInt()
    } catch (e: Exception) {
        -1500 to 1500
    }

    fun bandLevel(b: Int): Int = try { eq!!.getBandLevel(b.toShort()).toInt() } catch (e: Exception) { 0 }

    fun setBand(context: Context, b: Int, mb: Int) {
        try {
            eq?.enabled = true
            eq?.setBandLevel(b.toShort(), mb.toShort())
            prefs(context).edit()
                .putString("profile", "custom")
                .putBoolean("enabled", true)
                .putInt("band_$b", mb)
                .putInt("bass", bassStrength())
                .putInt("loud", loudGain())
                .apply()
        } catch (e: Exception) {}
    }

    fun bassStrength(): Int = try { bass?.roundedStrength?.toInt() ?: 0 } catch (e: Exception) { 0 }

    fun loudGain(): Int = try { loud?.targetGain?.toInt() ?: 0 } catch (e: Exception) { 0 }

    fun setBass(context: Context, strength: Int) {
        try {
            bass?.enabled = true
            bass?.setStrength(strength.coerceIn(0, 1000).toShort())
            prefs(context).edit()
                .putInt("bass", strength)
                .putString("profile", "custom")
                .putBoolean("enabled", true)
                .apply()
        } catch (e: Exception) {}
    }

    private fun gainDbAt(points: List<Pair<Int, Float>>, hz: Int): Float {
        if (hz <= points.first().first) return points.first().second
        if (hz >= points.last().first) return points.last().second
        for (i in 0 until points.size - 1) {
            val f0 = points[i].first
            val g0 = points[i].second
            val f1 = points[i + 1].first
            val g1 = points[i + 1].second
            if (hz in f0..f1) {
                val t = (Math.log(hz.toDouble()) - Math.log(f0.toDouble())) /
                    (Math.log(f1.toDouble()) - Math.log(f0.toDouble()))
                return (g0 + t * (g1 - g0)).toFloat()
            }
        }
        return 0f
    }
}
