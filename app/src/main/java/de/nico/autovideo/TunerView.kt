package de.nico.autovideo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Vollbild-Cockpit im Tuning-Stil: LED-Schaltblitz, Drehzahl-Bogen aus LED-Segmenten,
 * Digitalzahlen (7-Segment, kursiv, leuchtend) und LED-Balken. Wird auf eine Fläche von
 * 1600 x 900 gezeichnet und passend skaliert (Handy und Auto-Display).
 */
class TunerView(context: Context) : View(context) {
    private val W = 1600f
    private val H = 900f

    var data: Obd.Data = Obd.Data()
        private set
    var settings: CarMonitor.Settings = CarMonitor.Settings(6200, 3000, 80, 90)
    var status: String = "Nicht verbunden"
    var warnings: List<String> = emptyList()
    var sprintText: String = ""
    var onSprintTap: (() -> Unit)? = null
    var onSettingsTap: (() -> Unit)? = null

    private var lastDataAt = 0L
    private var peakBoost = -9f

    fun setData(d: Obd.Data) {
        data = d
        lastDataAt = SystemClock.uptimeMillis()
        d.mapKpa?.let { val b = (it - 101) / 100f; if (b > peakBoost) peakBoost = b }
    }

    // ---------- Farben ----------
    private val GREEN = Color.parseColor("#2BE36B")
    private val YELLOW = Color.parseColor("#FFD21F")
    private val ORANGE = Color.parseColor("#FF8A1F")
    private val RED = Color.parseColor("#FF2A2A")
    private val ICE = Color.parseColor("#4FC3F7")
    private val COPPER = Color.parseColor("#FF8A2B")

    private fun col(c: Int, a: Int): Int = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))

    // ---------- Zeichenwerkzeuge ----------
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
    }
    private val path = Path()
    private val rect = RectF()
    private val arcRect = RectF()

    private val carbon: Paint = Paint().apply {
        val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        for (x in 0 until 8) for (y in 0 until 8) {
            val a = ((x / 4) + (y / 4)) % 2
            val base = if (a == 0) 0x16 else 0x0C
            val hi = if ((x + y) % 4 == 0) 4 else 0
            val v = base + hi
            bmp.setPixel(x, y, Color.rgb(v, v, v + 2))
        }
        shader = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    private var vignette: RadialGradient? = null
    private var vw = 0
    private var vh = 0

    // ---------- Anzeigewerte (geglättet) ----------
    private var dRpm = 0f
    private var dSpeed = 0f
    private var dBoost = 0f
    private var lastFrame = 0L

    // ---------- Hauptzeichnung ----------
    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrame == 0L) 16L else (now - lastFrame).coerceIn(1L, 100L)
        lastFrame = now
        val k = min(1f, dt / 60f)

        val d = data
        val fresh = now - lastDataAt < 3000
        dRpm += ((if (fresh) (d.rpm ?: 0) else 0) - dRpm) * k
        dSpeed += ((if (fresh) (d.speed ?: 0) else 0) - dSpeed) * min(1f, dt / 90f)
        val boostTarget = if (fresh) (d.mapKpa?.let { (it - 101) / 100f } ?: -1f) else -1f
        dBoost += (boostTarget - dBoost) * k

        val s = settings
        val cold = if (fresh) CarMonitor.isCold(d, s) else null
        val limit = (if (cold == true) s.coldMaxRpm else s.shiftRpm).toFloat()
        val start = (limit - if (cold == true) 1500f else 2500f).coerceAtLeast(800f)

        val sw = width.toFloat()
        val sh = height.toFloat()
        // Hintergrund: Carbon + Vignette
        canvas.drawRect(0f, 0f, sw, sh, carbon)
        if (vignette == null || vw != width || vh != height) {
            vw = width
            vh = height
            vignette = RadialGradient(
                sw / 2f, sh / 2f, maxOf(sw, sh) * 0.75f,
                intArrayOf(Color.TRANSPARENT, Color.argb(190, 0, 0, 0)), floatArrayOf(0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        fill.shader = vignette
        canvas.drawRect(0f, 0f, sw, sh, fill)
        fill.shader = null

        val sc = min(sw / W, sh / H)
        canvas.save()
        canvas.translate((sw - W * sc) / 2f, (sh - H * sc) / 2f)
        canvas.scale(sc, sc)

        val accent = if (cold == true) ICE else COPPER
        val shiftNow = dRpm >= limit - 50f && fresh
        val blinkOn = (now / 90L) % 2L == 0L

        drawShiftBar(canvas, dRpm, start, limit, shiftNow, blinkOn)
        drawPill(canvas, cold, limit, accent, d)
        drawRpm(canvas, dRpm, limit)
        drawSpeed(canvas, dSpeed.toInt(), accent, fresh)

        // LED-Balken rechts
        val bx = 960f
        val bw = 580f
        val boostFrac = ((dBoost + 1f) / 2.6f).coerceIn(0f, 1f)
        val peakFrac = if (peakBoost > -5f) ((peakBoost + 1f) / 2.6f).coerceIn(0f, 1f) else null
        val boostTxt = if (fresh && d.mapKpa != null) String.format("%.2f BAR", dBoost) else "—"
        drawBar(canvas, "LADEDRUCK", boostTxt, bx, 470f, bw, if (fresh && d.mapKpa != null) boostFrac else null, peakFrac) {
            zone(it, 0.885f, 0.96f)
        }
        val cool = d.coolant
        drawBar(canvas, "KÜHLWASSER", cool?.let { "$it °C" } ?: "—", bx, 540f, bw,
            cool?.let { ((it - 40f) / 90f).coerceIn(0f, 1f) }, null) { zone(it, 0.72f, 0.8f) }
        val oil = d.oilTemp
        drawBar(canvas, "ÖL", oil?.let { "$it °C" } ?: "—", bx, 610f, bw,
            oil?.let { ((it - 40f) / 110f).coerceIn(0f, 1f) }, null) { zone(it, 0.77f, 0.86f) }
        val volt = d.volt
        drawBar(canvas, "SPANNUNG", volt?.let { String.format("%.1f V", it) } ?: "—", bx, 680f, bw,
            volt?.let { ((it - 10f) / 6f).coerceIn(0f, 1f) }, null) { p ->
            when {
                p < 0.33f -> RED
                p < 0.46f -> YELLOW
                else -> GREEN
            }
        }
        val load = d.load
        drawBar(canvas, "MOTORLAST", load?.let { "$it %" } ?: "—", bx, 750f, bw,
            load?.let { (it / 100f).coerceIn(0f, 1f) }, null) { zone(it, 0.85f, 0.95f) }

        // 0–100
        if (sprintText.isNotEmpty()) {
            text.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
            text.textSize = 34f
            text.textAlign = Paint.Align.LEFT
            text.color = Color.LTGRAY
            canvas.drawText(sprintText.replace("\n", "   ·   "), 90f, 800f, text)
        }

        // Status (klein) und Warnung
        text.textSize = 24f
        text.textAlign = Paint.Align.LEFT
        text.color = Color.GRAY
        canvas.drawText(if (fresh) status else "KEINE DATEN  ·  $status", 90f, 880f, text)

        if (warnings.isNotEmpty()) {
            val pulse = (now / 350L) % 2L == 0L
            fill.color = Color.argb(if (pulse) 235 else 170, 200, 20, 20)
            rect.set(60f, 818f, W - 60f, 890f)
            canvas.drawRoundRect(rect, 14f, 14f, fill)
            text.textSize = 40f
            text.textAlign = Paint.Align.CENTER
            text.color = Color.WHITE
            canvas.drawText(warnings[0] + if (warnings.size > 1) "   (+${warnings.size - 1})" else "", W / 2f, 868f, text)
        }

        if (shiftNow) {
            stroke.color = Color.argb(if (blinkOn) 110 else 0, 255, 30, 30)
            stroke.strokeWidth = 36f
            stroke.strokeCap = Paint.Cap.BUTT
            rect.set(0f, 0f, W, H)
            canvas.drawRect(rect, stroke)
        }

        // Zahnrad für Einstellungen
        text.textSize = 46f
        text.textAlign = Paint.Align.RIGHT
        text.color = Color.argb(150, 255, 255, 255)
        canvas.drawText("⚙", W - 50f, 168f, text)

        canvas.restore()
        postInvalidateOnAnimation()
    }

    private fun zone(p: Float, warn: Float, red: Float): Int = when {
        p >= red -> RED
        p >= warn -> ORANGE
        else -> GREEN
    }

    // ---------- Schaltblitz ----------
    private val ledLit = BooleanArray(12)
    private val ledChange = LongArray(12)

    private fun drawShiftBar(c: Canvas, rpm: Float, start: Float, limit: Float, flash: Boolean, blinkOn: Boolean) {
        val per = 12
        val x0 = 70f
        val x1 = W - 70f
        val gap = 10f
        val sk = 16f
        val segW = ((x1 - x0) - gap * (per * 2 - 1)) / (per * 2)
        val y = 30f
        val h = 74f
        val p = ((rpm - start) / (limit - start)).coerceIn(0f, 1f)
        val now = SystemClock.uptimeMillis()
        for (i in 0 until per) {
            val want = p * per > i
            if (want != ledLit[i]) {
                ledLit[i] = want
                ledChange[i] = now
            }
            // Jede Lampe: beim Angehen kurz grün, dann rot; beim Ausgehen kurz grün, dann aus
            val color: Int
            val lit: Boolean
            if (flash) {
                color = RED
                lit = blinkOn
            } else if (ledChange[i] != 0L && now - ledChange[i] < 130L) {
                color = GREEN
                lit = true
            } else {
                color = RED
                lit = want
            }
            drawLed(c, x0 + i * (segW + gap), y, segW, h, sk, color, lit)
            drawLed(c, x1 - segW - i * (segW + gap), y, segW, h, -sk, color, lit)
        }
    }

    private fun drawLed(c: Canvas, x: Float, y: Float, w: Float, h: Float, sk: Float, color: Int, lit: Boolean) {
        path.reset()
        path.moveTo(x + sk, y)
        path.lineTo(x + w + sk, y)
        path.lineTo(x + w, y + h)
        path.lineTo(x, y + h)
        path.close()
        if (lit) {
            stroke.strokeWidth = 28f
            stroke.color = col(color, 40)
            c.drawPath(path, stroke)
            stroke.strokeWidth = 13f
            stroke.color = col(color, 90)
            c.drawPath(path, stroke)
            fill.color = color
            c.drawPath(path, fill)
            // heller Streifen oben: Glanz
            path.reset()
            path.moveTo(x + sk * 0.95f + 4f, y + 4f)
            path.lineTo(x + w + sk * 0.95f - 4f, y + 4f)
            path.lineTo(x + w + sk * 0.62f - 4f, y + h * 0.36f)
            path.lineTo(x + sk * 0.62f + 4f, y + h * 0.36f)
            path.close()
            fill.color = Color.argb(110, 255, 255, 255)
            c.drawPath(path, fill)
        } else {
            fill.color = col(color, 34)
            c.drawPath(path, fill)
            stroke.strokeWidth = 2f
            stroke.color = col(color, 80)
            c.drawPath(path, stroke)
        }
    }

    // ---------- Drehzahl ----------
    private fun drawRpm(c: Canvas, rpm: Float, limit: Float) {
        val cx = 470f
        val cy = 570f
        val r = 320f
        val th = 44f
        val maxR = 8000f
        val n = 80
        val seg = 240f / n
        arcRect.set(cx - r, cy - r, cx + r, cy + r)
        stroke.strokeCap = Paint.Cap.BUTT
        for (i in 0 until n) {
            val v = (i + 0.5f) / n * maxR
            val color = when {
                v >= limit -> RED
                v >= limit * 0.88f -> ORANGE
                v >= limit * 0.7f -> YELLOW
                else -> GREEN
            }
            val a = 150f + i * seg
            if (v <= rpm) {
                stroke.strokeWidth = th + 24f
                stroke.color = col(color, 45)
                c.drawArc(arcRect, a, seg - 0.8f, false, stroke)
                stroke.strokeWidth = th
                stroke.color = color
                c.drawArc(arcRect, a, seg - 0.8f, false, stroke)
            } else {
                stroke.strokeWidth = th
                stroke.color = col(color, 34)
                c.drawArc(arcRect, a, seg - 0.8f, false, stroke)
            }
        }
        // Skala 0–8
        val rin = r - th / 2f - 14f
        text.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
        text.textSize = 38f
        text.textAlign = Paint.Align.CENTER
        for (kk in 0..8) {
            val ang = Math.toRadians((150.0 + 240.0 * kk / 8.0))
            val ca = cos(ang).toFloat()
            val sa = sin(ang).toFloat()
            stroke.strokeWidth = 4f
            stroke.color = Color.argb(170, 255, 255, 255)
            c.drawLine(cx + ca * rin, cy + sa * rin, cx + ca * (rin - 20f), cy + sa * (rin - 20f), stroke)
            text.color = if (kk * 1000f >= limit) RED else Color.WHITE
            c.drawText(kk.toString(), cx + ca * (rin - 56f), cy + sa * (rin - 56f) + 13f, text)
        }
        // Zahl in der Mitte
        val txt = rpm.toInt().coerceIn(0, 9999).toString().padStart(4, ' ')
        drawNumber(c, txt, cx - 150f, 520f, 62f, 110f, 14f, 16f, if (rpm >= limit - 50f) RED else Color.WHITE)
        text.textSize = 30f
        text.color = Color.GRAY
        text.textAlign = Paint.Align.CENTER
        c.drawText("U/MIN", cx, 660f, text)
    }

    // ---------- Pille (Kalt/Warm) ----------
    private fun drawPill(c: Canvas, cold: Boolean?, limit: Float, accent: Int, d: Obd.Data) {
        val msg: String
        val color: Int
        when (cold) {
            true -> {
                msg = "❄ KALTMODUS  ·  MAX ${limit.toInt()} U/MIN  ·  ${d.coolant ?: "—"} °C"
                color = ICE
            }
            false -> {
                msg = "✓ MOTOR WARM  ·  SCHALTPUNKT ${limit.toInt()}"
                color = GREEN
            }
            null -> {
                msg = "WARTE AUF MOTORDATEN …"
                color = Color.GRAY
            }
        }
        rect.set(W / 2f - 380f, 124f, W / 2f + 380f, 178f)
        fill.color = col(color, 38)
        c.drawRoundRect(rect, 27f, 27f, fill)
        stroke.strokeWidth = 3f
        stroke.color = col(color, 190)
        c.drawRoundRect(rect, 27f, 27f, stroke)
        text.textSize = 30f
        text.textAlign = Paint.Align.CENTER
        text.color = if (cold == null) Color.LTGRAY else color
        c.drawText(msg, W / 2f, 163f, text)
    }

    // ---------- Tempo ----------
    private fun drawSpeed(c: Canvas, speed: Int, accent: Int, fresh: Boolean) {
        val txt = speed.coerceIn(0, 999).toString().padStart(3, ' ')
        drawNumber(c, txt, 975f, 205f, 170f, 250f, 34f, 26f, if (fresh) accent else Color.GRAY)
        text.textSize = 34f
        text.textAlign = Paint.Align.RIGHT
        text.color = Color.GRAY
        c.drawText("KM/H", W - 60f, 448f, text)
    }

    // ---------- 7-Segment ----------
    private fun drawNumber(c: Canvas, s: String, x: Float, y: Float, w: Float, h: Float, t: Float, gap: Float, color: Int) {
        var px = x
        for (ch in s) {
            drawDigit(c, ch, px, y, w, h, t, color)
            px += w + gap
        }
    }

    private fun drawDigit(c: Canvas, ch: Char, x: Float, y: Float, w: Float, h: Float, t: Float, color: Int) {
        val mask = when (ch) {
            '0' -> 63; '1' -> 6; '2' -> 91; '3' -> 79; '4' -> 102
            '5' -> 109; '6' -> 125; '7' -> 7; '8' -> 127; '9' -> 111
            '-' -> 64
            else -> 0
        }
        c.save()
        c.translate(0f, y + h)
        c.skew(-0.16f, 0f)
        c.translate(0f, -(y + h))
        val gp = t * 0.18f
        for (sIdx in 0 until 7) {
            when (sIdx) {
                0 -> rect.set(x + t * 0.5f + gp, y, x + w - t * 0.5f - gp, y + t)
                1 -> rect.set(x + w - t, y + t * 0.5f + gp, x + w, y + h / 2f - gp)
                2 -> rect.set(x + w - t, y + h / 2f + gp, x + w, y + h - t * 0.5f - gp)
                3 -> rect.set(x + t * 0.5f + gp, y + h - t, x + w - t * 0.5f - gp, y + h)
                4 -> rect.set(x, y + h / 2f + gp, x + t, y + h - t * 0.5f - gp)
                5 -> rect.set(x, y + t * 0.5f + gp, x + t, y + h / 2f - gp)
                else -> rect.set(x + t * 0.5f + gp, y + h / 2f - t / 2f, x + w - t * 0.5f - gp, y + h / 2f + t / 2f)
            }
            if (mask and (1 shl sIdx) != 0) {
                val g = t * 0.4f
                rect.inset(-g, -g)
                fill.color = col(color, 48)
                c.drawRoundRect(rect, t, t, fill)
                rect.inset(g, g)
                fill.color = color
                c.drawRoundRect(rect, t / 2f, t / 2f, fill)
            } else {
                fill.color = col(color, 24)
                c.drawRoundRect(rect, t / 2f, t / 2f, fill)
            }
        }
        c.restore()
    }

    // ---------- LED-Balken ----------
    private fun drawBar(
        c: Canvas, label: String, value: String, x: Float, y: Float, w: Float,
        frac: Float?, peak: Float?, colorOf: (Float) -> Int
    ) {
        text.textSize = 28f
        text.textAlign = Paint.Align.LEFT
        text.color = Color.LTGRAY
        c.drawText(label, x, y + 26f, text)
        text.textSize = 36f
        text.textAlign = Paint.Align.RIGHT
        text.color = Color.WHITE
        c.drawText(value, x + w, y + 28f, text)

        val n = 32
        val gap = 4f
        val sw = (w - gap * (n - 1)) / n
        val y0 = y + 38f
        val h = 24f
        for (i in 0 until n) {
            val pos = (i + 0.5f) / n
            val color = colorOf(pos)
            val lit = frac != null && pos <= frac
            val sx = x + i * (sw + gap)
            if (lit) {
                rect.set(sx - 3f, y0 - 3f, sx + sw + 3f, y0 + h + 3f)
                fill.color = col(color, 55)
                c.drawRoundRect(rect, 5f, 5f, fill)
                rect.set(sx, y0, sx + sw, y0 + h)
                fill.color = color
                c.drawRoundRect(rect, 4f, 4f, fill)
            } else {
                rect.set(sx, y0, sx + sw, y0 + h)
                fill.color = col(color, 34)
                c.drawRoundRect(rect, 4f, 4f, fill)
            }
        }
        if (peak != null) {
            stroke.strokeWidth = 4f
            stroke.color = Color.WHITE
            val px = x + peak * w
            c.drawLine(px, y0 - 7f, px, y0 + h + 7f, stroke)
        }
    }

    // ---------- Antippen ----------
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) return true
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            val sc = min(width / W, height / H)
            val lx = (e.x - (width - W * sc) / 2f) / sc
            val ly = (e.y - (height - H * sc) / 2f) / sc
            if (lx > 1440f && ly in 100f..200f) {
                onSettingsTap?.invoke()
            } else if (lx in 940f..1560f && ly in 190f..460f) {
                onSprintTap?.invoke()
            } else if (lx in 940f..1560f && ly in 460f..540f) {
                peakBoost = -9f
            }
            performClick()
            return true
        }
        return super.onTouchEvent(e)
    }

    override fun performClick(): Boolean = super.performClick()
}
