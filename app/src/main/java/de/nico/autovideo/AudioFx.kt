package de.nico.autovideo

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer

/**
 * Klang-Effekte (Equalizer, Subwoofer/Bass-Boost, Lautstärke-Boost, Lautstärke-Maximierer).
 *
 * Wirkt auf den Ton von AutoVideo und – wenn "Klang für alle Apps" an ist – auch auf
 * andere Apps wie Spotify, die ihre Audio-Sitzung für Equalizer freigeben.
 * Optional kann zusätzlich der systemweite Ausgang (Sitzung 0) versucht werden.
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
        Preset("deep", "Tiefbass", 8, -1, 0, 90, 800, 0),
        Preset("pop", "Pop", 4, -1, 4, 20, 400, 0),
        Preset("hiphop", "Hip-Hop", 8, -1, 3, 60, 800, 0),
        Preset("edm", "EDM / Elektro", 8, -2, 5, 70, 900, 0),
        Preset("rnb", "R&B", 6, 1, 2, 40, 600, 0),
        Preset("rock", "Rock", 6, -2, 4, 25, 500, 0),
        Preset("latin", "Latin", 5, 0, 4, 20, 400, 0),
        Preset("jazz", "Jazz", 3, 1, 3, 0, 200, 0),
        Preset("classic", "Klassik", 2, 0, 3, 0, 0, 0),
        Preset("acoustic", "Akustik", 2, 2, 3, 0, 100, 0),
        Preset("treble", "Höhen klar", 1, 0, 7, 0, 100, 0),
        Preset("vocal", "Stimme / Podcast", -4, 4, 2, 0, 0, 300),
        Preset("vshape", "Bass + Höhen", 7, -4, 7, 40, 600, 0),
        Preset("loud", "Maximal laut", 4, 2, 4, 30, 500, 600),
        Preset("night", "Nacht", 3, 2, 3, 10, 300, 900)
    )

    const val TONE_MIN = -10
    const val TONE_MAX = 10
    const val BOOST_MAX = 24
    const val DEFAULT_BOOST = 9
    const val MAX_LEVELS = 3
    const val DEFAULT_MAX_LEVEL = 2
    private const val SUB_EXTRA_DB = 8f
    private const val GLOBAL_SESSION = 0

    private class Chain(val session: Int) {
        var eq: Equalizer? = null
        var bass: BassBoost? = null
        var loud: LoudnessEnhancer? = null
        var dyn: DynamicsProcessing? = null

        fun release() {
            try { eq?.release() } catch (e: Throwable) {}
            try { bass?.release() } catch (e: Throwable) {}
            try { loud?.release() } catch (e: Throwable) {}
            try { dyn?.release() } catch (e: Throwable) {}
        }
    }

    private val chains = LinkedHashMap<Int, Chain>()
    private var appContext: Context? = null
    private var ownSession = -1
    @Volatile private var globalActive = false
    @Volatile private var gateOpen = true

    private fun prefs(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences("audiofx", Context.MODE_PRIVATE)

    // ---------- Sitzungen ----------

    /** Eigene Audio-Sitzung von AutoVideo. */
    @Synchronized
    fun init(context: Context, sessionId: Int) {
        appContext = context.applicationContext
        ownSession = sessionId
        addSession(context, sessionId)
    }

    /** Audio-Sitzung einer anderen App (z. B. Spotify) oder des Systems hinzufügen. */
    @Synchronized
    fun addSession(context: Context, session: Int) {
        appContext = context.applicationContext
        if (chains.containsKey(session)) {
            applyAll()
            return
        }
        val ch = Chain(session)
        try { ch.eq = Equalizer(1000, session) } catch (e: Throwable) {}
        try { ch.bass = BassBoost(1000, session) } catch (e: Throwable) {}
        try { ch.loud = LoudnessEnhancer(session) } catch (e: Throwable) {}
        try { ch.dyn = createDyn(session) } catch (e: Throwable) {}
        if (ch.eq == null && ch.bass == null && ch.loud == null && ch.dyn == null) return
        chains[session] = ch
        applyAll()
    }

    @Synchronized
    fun removeSession(session: Int) {
        if (session == ownSession) return
        chains.remove(session)?.release()
        applyAll()
    }

    /** Wird vom Dienst "Klang für alle Apps" ein- und ausgeschaltet. */
    @Synchronized
    fun setGlobal(context: Context, on: Boolean) {
        appContext = context.applicationContext
        globalActive = on
        if (on) {
            if (systemWide(context)) addSession(context, GLOBAL_SESSION)
        } else {
            val foreign = chains.keys.filter { it != ownSession }
            for (s in foreign) chains.remove(s)?.release()
        }
        applyAll()
    }

    /** Ob die Effekte für andere Apps gerade wirken dürfen (z. B. nur mit Android Auto). */
    @Synchronized
    fun setGate(open: Boolean) {
        gateOpen = open
        applyAll()
    }

    @Synchronized
    fun foreignSessionCount(): Int = chains.keys.count { it != ownSession && it != GLOBAL_SESSION }

    private fun systemWideActive(): Boolean =
        globalActive && gateOpen && chains[GLOBAL_SESSION]?.eq != null

    fun isAvailable(context: Context): Boolean =
        chains.values.any { it.eq != null || it.loud != null || it.dyn != null }

    // ---------- Einstellungen ----------

    val enabled: Boolean
        get() = appContext?.let { prefs(it).getBoolean("enabled", false) } ?: false

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("enabled", on).apply()
        applyAll()
    }

    fun globalWanted(c: Context) = prefs(c).getBoolean("global", false)
    fun setGlobalWanted(c: Context, v: Boolean) { prefs(c).edit().putBoolean("global", v).apply() }

    fun aaOnly(c: Context) = prefs(c).getBoolean("global_aa_only", true)
    fun setAaOnly(c: Context, v: Boolean) { prefs(c).edit().putBoolean("global_aa_only", v).apply() }

    fun systemWide(c: Context) = prefs(c).getBoolean("global0", false)

    @Synchronized
    fun setSystemWide(c: Context, v: Boolean) {
        prefs(c).edit().putBoolean("global0", v).apply()
        if (globalActive) {
            if (v) addSession(c, GLOBAL_SESSION) else chains.remove(GLOBAL_SESSION)?.release()
        }
        applyAll()
    }

    fun bassDb(c: Context) = prefs(c).getInt("bassDb", 0)
    fun midDb(c: Context) = prefs(c).getInt("midDb", 0)
    fun trebleDb(c: Context) = prefs(c).getInt("trebleDb", 0)
    fun subPct(c: Context) = prefs(c).getInt("subPct", 0)
    fun bassBoost(c: Context) = prefs(c).getInt("bassBoost", 0)
    fun boostDb(c: Context) = prefs(c).getInt("boostDb", DEFAULT_BOOST)

    /** Lautstärke-Maximierer: 0 aus, 1 mittel, 2 stark, 3 extrem (hebt leise Stellen an, begrenzt Spitzen). */
    fun maxLevel(c: Context) = prefs(c).getInt("maxLevel", DEFAULT_MAX_LEVEL)

    fun setMaxLevel(c: Context, v: Int) {
        prefs(c).edit().putInt("maxLevel", v.coerceIn(0, MAX_LEVELS)).apply()
        applyAll()
    }

    fun setBassDb(c: Context, v: Int) { saveFx(c, "bassDb", v.coerceIn(TONE_MIN, TONE_MAX)) }
    fun setMidDb(c: Context, v: Int) { saveFx(c, "midDb", v.coerceIn(TONE_MIN, TONE_MAX)) }
    fun setTrebleDb(c: Context, v: Int) { saveFx(c, "trebleDb", v.coerceIn(TONE_MIN, TONE_MAX)) }
    fun setSubPct(c: Context, v: Int) { saveFx(c, "subPct", v.coerceIn(0, 100)) }
    fun setBassBoost(c: Context, v: Int) { saveFx(c, "bassBoost", v.coerceIn(0, 1000)) }

    /** Lautstärke-Boost wirkt auch, wenn die übrigen Klang-Effekte aus sind. */
    fun setBoostDb(c: Context, v: Int) {
        prefs(c).edit().putInt("boostDb", v.coerceIn(0, BOOST_MAX)).apply()
        applyAll()
    }

    private fun saveFx(c: Context, key: String, v: Int) {
        prefs(c).edit().putInt(key, v).putBoolean("enabled", true).apply()
        applyAll()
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
        applyAll()
    }

    // ---------- Anwenden ----------

    @Synchronized
    private fun applyAll() {
        val c = appContext ?: return
        val sys = systemWideActive()
        for (ch in chains.values) applyTo(c, ch, sys)
    }

    private fun applyTo(c: Context, ch: Chain, systemWide: Boolean) {
        val p = prefs(c)
        val fxOn = p.getBoolean("enabled", false)
        val boost = p.getInt("boostDb", DEFAULT_BOOST)
        val foreignActive = globalActive && gateOpen
        val active = when {
            ch.session == GLOBAL_SESSION -> foreignActive
            // Wirkt der systemweite Ausgang, einzelne Sitzungen nicht doppelt bearbeiten
            systemWide -> false
            ch.session == ownSession -> true
            else -> foreignActive
        }
        val eqOn = active && fxOn

        try {
            ch.eq?.let { e ->
                if (eqOn) setBands(e, p)
                e.enabled = eqOn
            }
        } catch (ex: Throwable) {}

        try {
            ch.bass?.let { b ->
                if (eqOn) {
                    val strength = maxOf(p.getInt("bassBoost", 0), p.getInt("subPct", 0) * 10)
                    b.setStrength(strength.coerceIn(0, 1000).toShort())
                }
                b.enabled = eqOn
            }
        } catch (ex: Throwable) {}

        try {
            ch.loud?.let { l ->
                val gain = if (active) boost * 100 + (if (eqOn) p.getInt("loud", 0) else 0) else 0
                if (gain > 0) l.setTargetGain(gain)
                l.enabled = gain > 0
            }
        } catch (ex: Throwable) {}

        try {
            ch.dyn?.let { d ->
                val lvl = if (active) p.getInt("maxLevel", DEFAULT_MAX_LEVEL) else 0
                if (lvl > 0) configureDyn(d, lvl)
                d.enabled = lvl > 0
            }
        } catch (ex: Throwable) {}
    }

    /** Verdichter + Begrenzer: leise Stellen werden lauter, Spitzen bleiben unter 0 dB (kein Übersteuern). */
    private fun createDyn(session: Int): DynamicsProcessing? {
        if (Build.VERSION.SDK_INT < 28) return null
        val cfg = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            2, false, 0, true, 1, false, 0, true
        ).build()
        return DynamicsProcessing(0, session, cfg)
    }

    private fun configureDyn(d: DynamicsProcessing, lvl: Int) {
        val thr: Float
        val ratio: Float
        val post: Float
        when (lvl) {
            1 -> { thr = -26f; ratio = 2.5f; post = 10f }
            2 -> { thr = -30f; ratio = 3f; post = 14f }
            else -> { thr = -34f; ratio = 4f; post = 20f }
        }
        val band = DynamicsProcessing.MbcBand(true, 20000f, 10f, 150f, ratio, thr, 6f, -90f, 1f, 0f, post)
        d.setMbcBandAllChannelsTo(0, band)
        val lim = DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 20f, -1f, 0f)
        d.setLimiterAllChannelsTo(lim)
    }

    private fun setBands(e: Equalizer, p: SharedPreferences) {
        val bassDb = p.getInt("bassDb", 0)
        val midDb = p.getInt("midDb", 0)
        val trebleDb = p.getInt("trebleDb", 0)
        val subPct = p.getInt("subPct", 0)
        val range = e.bandLevelRange
        val min = range[0].toInt()
        val max = range[1].toInt()
        val n = e.numberOfBands.toInt()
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
    }
}
