package app.mg4dash.radiopage

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import app.mg4dash.R
import java.util.Locale

/**
 * Cadran FM — PORTAGE SWI68, dans l'esprit de MG4 Radio Dash : piste en dégradé, graduations,
 * cœurs rouges sur les favoris, curseur lumineux. Glisser le curseur règle la fréquence
 * (pas de 100 kHz), le réglage part quand on relâche.
 */
class FmDial(context: Context) : View(context) {
    var minKhz = 87_500; var maxKhz = 108_000; var stepKhz = 100
    /** Fréquence en cours (kHz), 0 = inconnue. */
    var currentKhz = 0; set(v) { if (dragKhz == null) { field = v; invalidate() } }
    var favourites: List<Int> = emptyList(); set(v) { field = v; invalidate() }
    /** Fréquence affichée pendant le glissement (aperçu). */
    var onPreview: ((Int) -> Unit)? = null
    var onTune: ((Int) -> Unit)? = null

    private var dragKhz: Int? = null
    private val d = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 6 * d; strokeCap = Paint.Cap.ROUND }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.5f * d }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13 * d; textAlign = Paint.Align.CENTER }
    private val heart = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 14 * d; textAlign = Paint.Align.CENTER; color = 0xFFFF5252.toInt() }
    private val cursor = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun xOf(khz: Int): Float {
        val pad = 20 * d
        return pad + (width - 2 * pad) * (khz - minKhz).toFloat() / (maxKhz - minKhz)
    }

    private fun khzOf(x: Float): Int {
        val pad = 20 * d
        val f = ((x - pad) / (width - 2 * pad)).coerceIn(0f, 1f)
        val raw = minKhz + f * (maxKhz - minKhz)
        return (Math.round(raw / stepKhz) * stepKhz).coerceIn(minKhz, maxKhz)
    }

    override fun onDraw(c: Canvas) {
        val accent = app.mg4dash.ui.Themes.color(context, R.color.accent_action)
        val sub = app.mg4dash.ui.Themes.color(context, R.color.text_sub)
        val cy = height * 0.58f
        track.shader = LinearGradient(xOf(minKhz), 0f, xOf(maxKhz), 0f, (accent and 0x00FFFFFF) or 0x55000000, accent, Shader.TileMode.CLAMP)
        c.drawLine(xOf(minKhz), cy, xOf(maxKhz), cy, track)
        tick.color = sub; label.color = sub
        var k = (minKhz / 1000) * 1000
        while (k <= maxKhz) {
            if (k >= minKhz) {
                val big = (k / 1000) % 2 == 0
                c.drawLine(xOf(k), cy + 8 * d, xOf(k), cy + (if (big) 18 else 13) * d, tick)
                if (big) c.drawText("${k / 1000}", xOf(k), cy + 34 * d, label)
            }
            k += 1000
        }
        favourites.forEach { f -> if (f in minKhz..maxKhz) c.drawText("♥", xOf(f), cy - 12 * d, heart) }
        val shown = dragKhz ?: currentKhz
        if (shown in minKhz..maxKhz) {
            val x = xOf(shown)
            glow.color = (accent and 0x00FFFFFF) or 0x44000000
            c.drawCircle(x, cy, 18 * d, glow)
            cursor.color = accent
            c.drawCircle(x, cy, 10 * d, cursor)
            cursor.color = 0xFFFFFFFF.toInt()
            c.drawCircle(x, cy, 4 * d, cursor)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val k = khzOf(e.x)
                if (k != dragKhz) { dragKhz = k; onPreview?.invoke(k); invalidate() }
            }
            MotionEvent.ACTION_UP -> {
                dragKhz?.let { currentKhz = it; dragKhz = null; onTune?.invoke(it) }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { dragKhz = null; invalidate() }
        }
        return true
    }

    companion object {
        fun label(khz: Int) = String.format(Locale.getDefault(), "%.1f MHz", khz / 1000f)
    }
}
