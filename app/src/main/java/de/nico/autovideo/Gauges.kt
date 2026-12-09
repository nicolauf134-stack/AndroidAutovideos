package de.nico.autovideo

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Rundinstrument im Seat-Stil (Kupfer, roter Bereich, Nadel). */
class GaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var minV = 0f
    var maxV = 100f
    var warnFrom: Float? = null
        set(v) { field = v; invalidate() }
    var label = ""
    var unit = ""
    var decimals = 0
    var value: Float? = null
        set(v) { field = v; invalidate() }

    private val startAngle = 150f
    private val sweep = 240f
    private val dp = resources.displayMetrics.density
    private val oval = RectF()

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = 0xFF232C45.toInt()
    }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = 0xFFC9874A.toInt()
    }
    private val warn = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = 0xFFE74C3C.toInt()
    }
    private val warnDim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT; color = 0x66E74C3C
    }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x88FFFFFF.toInt(); strokeWidth = 1.5f * dp
    }
    private val needle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; strokeWidth = 3f * dp; strokeCap = Paint.Cap.ROUND
    }
    private val valueText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val smallText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF8C96B5.toInt(); textAlign = Paint.Align.CENTER
    }

    private fun frac(v: Float): Float = ((v - minV) / (maxV - minV)).coerceIn(0f, 1f)

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val size = kotlin.math.min(width, height).toFloat()
        if (size <= 0f) return
        val sw = size * 0.07f
        val cx = width / 2f
        val cy = height / 2f + size * 0.05f
        val r = size / 2f - sw
        oval.set(cx - r, cy - r, cx + r, cy + r)
        track.strokeWidth = sw
        arc.strokeWidth = sw
        warn.strokeWidth = sw
        warnDim.strokeWidth = sw

        c.drawArc(oval, startAngle, sweep, false, track)
        val wf = warnFrom
        if (wf != null) {
            val f = frac(wf)
            c.drawArc(oval, startAngle + sweep * f, sweep * (1f - f), false, warnDim)
        }
        val v = value
        if (v != null) {
            val p = if (wf != null && v >= wf) warn else arc
            c.drawArc(oval, startAngle, sweep * frac(v), false, p)
        }

        // Skala
        for (i in 0..10) {
            val a = Math.toRadians((startAngle + sweep * i / 10f).toDouble())
            val r1 = r - sw * 1.1f
            val r2 = r - sw * (if (i % 5 == 0) 2.0f else 1.6f)
            c.drawLine(
                cx + (r1 * cos(a)).toFloat(), cy + (r1 * sin(a)).toFloat(),
                cx + (r2 * cos(a)).toFloat(), cy + (r2 * sin(a)).toFloat(), tick
            )
        }

        // Nadel
        if (v != null) {
            val a = Math.toRadians((startAngle + sweep * frac(v)).toDouble())
            val rn = r - sw * 1.8f
            c.drawLine(cx, cy, cx + (rn * cos(a)).toFloat(), cy + (rn * sin(a)).toFloat(), needle)
        }
        c.drawCircle(cx, cy, sw * 0.45f, needle)

        valueText.textSize = size * 0.17f
        val txt = if (v == null) "—" else String.format(Locale.GERMANY, "%.${decimals}f", v)
        c.drawText(txt, cx, cy + r * 0.62f, valueText)
        smallText.textSize = size * 0.075f
        val sub = if (unit.isEmpty()) label else "$label · $unit"
        c.drawText(sub, cx, cy + r * 0.62f + size * 0.1f, smallText)
    }
}

/** Schaltblitz: LED-Leiste grün, gelb, rot; am Schaltpunkt blinkt alles. */
class ShiftLightView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var shiftRpm = 6200
    var startRpm = 4200
    var rpm: Int? = null
        set(v) {
            field = v
            val shifting = v != null && v >= shiftRpm
            if (shifting && !blinking) {
                blinking = true
                blinkOn = true
                post(blinker)
            } else if (!shifting && blinking) {
                blinking = false
                removeCallbacks(blinker)
                blinkOn = true
            }
            invalidate()
        }

    private val count = 12
    private val dp = resources.displayMetrics.density
    private var blinking = false
    private var blinkOn = true
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val colors = IntArray(count) { i ->
        when {
            i < 4 -> 0xFF2ECC71.toInt()
            i < 8 -> 0xFFF1C40F.toInt()
            else -> 0xFFE74C3C.toInt()
        }
    }

    private val blinker = object : Runnable {
        override fun run() {
            if (!blinking) return
            blinkOn = !blinkOn
            invalidate()
            postDelayed(this, 90)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(blinker)
        blinking = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val r = rpm ?: 0
        val span = (shiftRpm - startRpm).coerceAtLeast(1)
        val lit = if (r <= startRpm) 0 else ((r - startRpm).toFloat() / span * count).toInt().coerceIn(0, count)
        val gap = 5f * dp
        val w = (width - gap * (count + 1)) / count
        val h = height - 2 * gap
        if (w <= 0f || h <= 0f) return
        val rad = min(w, h) * 0.3f
        for (i in 0 until count) {
            val x = gap + i * (w + gap)
            val on = if (blinking) blinkOn else i < lit
            paint.color = when {
                !on -> 0xFF1A2033.toInt()
                blinking -> 0xFFFF2D2D.toInt()
                else -> colors[i]
            }
            rect.set(x, gap, x + w, gap + h)
            c.drawRoundRect(rect, rad, rad, paint)
        }
    }
}
